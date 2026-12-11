/*
 * Copyright (c) 2015, WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
 *
 * WSO2 Inc. licenses this file to you under the Apache License,
 * Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package io.ballerina.stdlib.http.transport.message;

import io.ballerina.stdlib.http.api.HttpConstants;
import io.ballerina.stdlib.http.transport.contract.Constants;
import io.ballerina.stdlib.http.transport.contract.HttpResponseFuture;
import io.ballerina.stdlib.http.transport.contract.ServerConnectorFuture;
import io.ballerina.stdlib.http.transport.contract.exceptions.ServerConnectorException;
import io.ballerina.stdlib.http.transport.contractimpl.DefaultHttpResponseFuture;
import io.ballerina.stdlib.http.transport.contractimpl.HttpWsServerConnectorFuture;
import io.ballerina.stdlib.http.transport.contractimpl.common.states.Http2MessageStateContext;
import io.ballerina.stdlib.http.transport.contractimpl.listener.states.ListenerReqRespStateManager;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.DefaultHttpHeaders;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.DefaultHttpResponse;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpMessage;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.LastHttpContent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.concurrent.TimeUnit.MILLISECONDS;

/**
 * HTTP based representation for HttpCarbonMessage.
 */
public class HttpCarbonMessage {

    private static final Logger LOG = LoggerFactory.getLogger(HttpCarbonMessage.class);

    protected HttpMessage httpMessage;
    private EntityCollector blockingEntityCollector;
    private int entityWaitTime = Constants.ENDPOINT_TIMEOUT;
    private final Map<String, Object> properties =
            new HashMap<>(Constants.HTTP_CARBON_MESSAGE_PROPERTIES_MAP_DEFAULT_SIZE);

    private volatile MessageFuture messageFuture;
    private final ServerConnectorFuture httpOutboundRespFuture = new HttpWsServerConnectorFuture();
    private final DefaultHttpResponseFuture httpOutboundRespStatusFuture = new DefaultHttpResponseFuture();
    private final Observable contentObservable = new DefaultObservable();
    private final HttpHeaders httpTrailerHeaders = new DefaultLastHttpContent().trailingHeaders();
    // Read and written from the event loop while a content writer may be parked inside the
    // synchronized addHttpContent, so these accessors must never contend for that monitor.
    private volatile IOException ioException;
    public ListenerReqRespStateManager listenerReqRespStateManager;
    private Http2MessageStateContext http2MessageStateContext;
    private FullHttpMessageFuture fullHttpMessageFuture;

    private volatile long sequenceId; //Keep track of request/response order
    private ChannelHandlerContext sourceContext;
    private ChannelHandlerContext targetContext;
    private HttpPipeliningFuture pipeliningFuture;
    private volatile boolean keepAlive;
    private volatile boolean pipeliningEnabled;
    private volatile boolean passthrough = false;
    private boolean lastHttpContentArrived = false;
    private Exception contentFailure;
    // Opened once the body has arrived, failed or been rejected. Not this message's monitor, which a parked content
    // writer can hold.
    private final CountDownLatch bodyEnded = new CountDownLatch(1);
    private String httpVersion;
    private String httpMethod;
    private String requestUrl;
    private Integer httpStatusCode;
    private final AtomicInteger contentSize = new AtomicInteger(0);
    private volatile boolean contentReleased = false;
    private volatile boolean bodyDiscarded = false;
    private volatile Runnable streamCanceller;

    public HttpCarbonMessage(HttpMessage httpMessage, Listener contentListener) {
        this.httpMessage = httpMessage;
        setBlockingEntityCollector(new BlockingEntityCollector(Constants.ENDPOINT_TIMEOUT));
        this.contentObservable.setListener(contentListener);
    }

    public HttpCarbonMessage(HttpMessage httpMessage, int maxWaitTime, Listener contentListener) {
        this.httpMessage = httpMessage;
        setBlockingEntityCollector(new BlockingEntityCollector(maxWaitTime));
        this.entityWaitTime = maxWaitTime;
        this.contentObservable.setListener(contentListener);
    }

    public HttpCarbonMessage(HttpMessage httpMessage) {
        this.httpMessage = httpMessage;
        setBlockingEntityCollector(new BlockingEntityCollector(Constants.ENDPOINT_TIMEOUT));
    }

    /**
     * Add http content to HttpCarbonMessage. The message takes ownership of the content and releases it if the
     * content is rejected because of an earlier I/O error.
     *
     * @param httpContent chunks of the payload.
     */
    public synchronized void addHttpContent(HttpContent httpContent) {
        contentObservable.notifyAddListener(httpContent);
        if (contentFailure != null) {
            // The body already failed and its reader was told; content that still arrives would never be read.
            if (httpContent != null) {
                contentObservable.notifyGetListener(httpContent);
                httpContent.release();
            }
            return;
        }
        if (messageFuture != null) {
            if (ioException != null) {
                contentObservable.notifyGetListener(httpContent);
                httpContent.release();
                blockingEntityCollector.addHttpContent(new DefaultLastHttpContent());
                if (messageFuture.isMessageListenerSet()) {
                    messageFuture.notifyMessageListener(blockingEntityCollector.getHttpContent());
                }
                removeMessageFuture();
                throw new UncheckedIOException(this.getIoException());
            }
            blockingEntityCollector.addHttpContent(httpContent);
            if (messageFuture.isMessageListenerSet()) {
                messageFuture.notifyMessageListener(blockingEntityCollector.getHttpContent());
                //This should only be called once the message listener is set and the HttpContent is retrieved
                // from the blocking entity collector. Calling this before that will raise a race condition in
                // passthrough scenario.
                contentObservable.notifyGetListener(httpContent);
            }
            // We remove the feature as the message has reached it life time. If there is a need
            // for using the same message again, we need to set the future again and restart
            // the life-cycle.
            if (httpContent instanceof LastHttpContent) {
                removeMessageFuture();
                notifyBodyEnded();
            }
        } else {
            if (ioException != null) {
                contentObservable.notifyGetListener(httpContent);
                httpContent.release();
                blockingEntityCollector.addHttpContent(new DefaultLastHttpContent());
                throw new UncheckedIOException(this.getIoException());
            } else if (bodyDiscarded && httpContent != null) {
                dropLateContent(httpContent);
            } else {
                blockingEntityCollector.addHttpContent(httpContent);
                if (bodyDiscarded) {
                    // The reader stopped while this was being queued.
                    dropQueuedContent();
                }
            }
        }
    }

    /**
     * Gives up the rest of the body for a reader that stopped before its end, such as a stream closed early. What is
     * queued, and what still arrives, is released. The content listener is told about each, so reading resumes and
     * the rest of the body is drained.
     */
    public void discardBody() {
        bodyDiscarded = true;
        dropQueuedContent();
        Runnable canceller = streamCanceller;
        if (canceller != null) {
            canceller.run();
        }
    }

    /**
     * Discards the body of an inbound message that the application does not read, and marks the content as released,
     * so that a later read fails. Does nothing once the content is released, or while the body is being forwarded.
     *
     * @return whether the body was discarded
     */
    public boolean discardUnreadBody() {
        if (contentReleased || passthrough || isBodyOwnedByMessageListener()) {
            return false;
        }
        contentReleased = true;
        discardBody();
        return true;
    }

    /**
     * Sets how the transport stops the peer from sending the rest of the body once it is discarded. It runs each time
     * the body is discarded, from any thread, so it must act at most once.
     *
     * @param streamCanceller stops the rest of the body
     */
    public void setStreamCanceller(Runnable streamCanceller) {
        this.streamCanceller = streamCanceller;
    }

    private void dropQueuedContent() {
        blockingEntityCollector.dropQueuedContent(contentObservable::notifyGetListener);
    }

    private void dropLateContent(HttpContent httpContent) {
        contentObservable.notifyGetListener(httpContent);
        if (httpContent instanceof LastHttpContent) {
            // The end of the body stays observable, so nothing waits for it.
            LastHttpContent end = new DefaultLastHttpContent();
            end.setDecoderResult(httpContent.decoderResult());
            blockingEntityCollector.addHttpContent(end);
        }
        httpContent.release();
    }

    /**
     * Releases the content queued so far, for a body that failed part-way and that no reader will consume. Unlike
     * {@link #waitAndReleaseAllEntities()} it neither waits for the rest of the body nor marks the content as released,
     * so a later read reports the original failure.
     *
     * @param failure why the body failed
     */
    public void releaseQueuedContent(Throwable failure) {
        blockingEntityCollector.releaseQueuedContent(failure);
    }

    /**
     * Get the available content of HttpCarbonMessage.
     *
     * @return HttpContent.
     */
    public HttpContent getHttpContent() {
        HttpContent httpContent = this.blockingEntityCollector.getHttpContent();
        // Null once the collector has timed out waiting for content, and the listeners dereference what they
        // are handed, so there is nothing to report to them in that case.
        if (httpContent != null) {
            this.contentObservable.notifyGetListener(httpContent);
            this.contentSize.addAndGet(httpContent.content().readableBytes());
        }
        return httpContent;
    }

    public synchronized MessageFuture getHttpContentAsync() {
        this.messageFuture = new MessageFuture(this);
        return this.messageFuture;
    }

    /**
     * @deprecated
     * @return the message body.
     */
    @Deprecated
    public ByteBuf getMessageBody() {
        return blockingEntityCollector.getMessageBody();
    }

    /**
     * Check if the payload empty.
     *
     * @return true or false.
     */
    public boolean isEmpty() {
        return blockingEntityCollector.isEmpty();
    }

    /**
     * Count the message length till the given message length and returns.
     * If the message length is shorter than the given length it returns with the
     * available message size. This method is blocking function. Hence, use with care.
     *
     * @param maxLength is the maximum length to count
     * @return counted length
     * @throws IllegalStateException if illegal state occurs in the absence of content
     */
    public long countMessageLengthTill(long maxLength) throws IllegalStateException {
        return this.blockingEntityCollector.countMessageLengthTill(maxLength);
    }

    /**
     * Return the length of entire payload. This is a blocking method.
     * @return the length.
     */
    @Deprecated
    public long getFullMessageLength() {
        return blockingEntityCollector.getFullMessageLength();
    }

    /**
     * @deprecated
     * @param msgBody the message body.
     */
    @Deprecated
    public void addMessageBody(ByteBuffer msgBody) {
        blockingEntityCollector.addMessageBody(msgBody);
    }

    public void completeMessage() {
        blockingEntityCollector.completeMessage();
    }

    /**
     * Returns the header map of the request.
     *
     * @return all headers.
     */
    public HttpHeaders getHeaders() {
        return this.httpMessage.headers();
    }

    /**
     * Return the value of the given header name.
     *
     * @param key name of the header.
     * @return value of the header.
     */
    public String getHeader(String key) {
        return httpMessage.headers().get(key);
    }

    /**
     * Set the header value for the given name.
     *
     * @param key header name.
     * @param value header value.
     */
    public void setHeader(String key, String value) {
        this.httpMessage.headers().set(key, value);
    }

    /**
     * Set the header value for the given name.
     *
     * @param key header name.
     * @param value header value as object.
     */
    public void setHeader(String key, Object value) {
        this.httpMessage.headers().set(key, value);
    }

    /**
     * Let you set a set of headers.
     *
     * @param httpHeaders set of headers that needs to be set.
     */
    public void setHeaders(HttpHeaders httpHeaders) {
        this.httpMessage.headers().setAll(httpHeaders);
    }

    /**
     * Add a new header value for the given name.
     *
     * @param key   header name.
     * @param value header value as a string.
     */
    public void addHeader(String key, String value) {

        this.httpMessage.headers().add(key, value);
    }

    /**
     * Add a new header value for the given name.
     *
     * @param key   header name.
     * @param value header value as an object.
     */
    public void addHeader(String key, Object value) {

        this.httpMessage.headers().add(key, value);
    }

    /**
     * Add a set of headers to the HTTP message.
     *
     * @param httpHeaders set of headers that needs to be set.
     */
    public void addHeaders(HttpHeaders httpHeaders) {

        this.httpMessage.headers().add(httpHeaders);
    }

    /**
     * Remove the header using header name.
     *
     * @param key header name.
     */
    public void removeHeader(String key) {
        httpMessage.headers().remove(key);
    }

    /**
     * Returns the trailer header map of the message. Dev should use this API to set/get trailer headers rather
     * dealing with LastHttpContent.
     *
     * @return all trailer headers.
     */
    public HttpHeaders getTrailerHeaders() {
        return httpTrailerHeaders;
    }

    public Object getProperty(String key) {
        return properties.get(key);
    }

    public synchronized void removeMessageFuture() {
        this.messageFuture = null;
        // To ensure that the carbon message is reusable.
        passthrough = false;
    }

    public Map<String, Object> getProperties() {
        return properties;
    }

    public void setProperty(String key, Object value) {
        properties.put(key, value);
    }

    public void removeProperty(String key) {
        properties.remove(key);
    }

    public String getHttpVersion() {
        return httpVersion;
    }

    public void setHttpVersion(String httpVersion) {
        this.httpVersion = httpVersion;
    }

    public String getHttpMethod() {
        return httpMethod;
    }

    public void setHttpMethod(String httpMethod) {
        this.httpMethod = httpMethod;
    }

    public String getRequestUrl() {
        return requestUrl;
    }

    public void setRequestUrl(String requestUrl) {
        this.requestUrl = requestUrl;
    }

    public Integer getHttpStatusCode() {
        return httpStatusCode;
    }

    public void setHttpStatusCode(Integer httpStatusCode) {
        this.httpStatusCode = httpStatusCode;
    }

    public String getReasonPhrase() {
        if (httpMessage instanceof DefaultHttpResponse) {
            return ((DefaultHttpResponse) httpMessage).status().reasonPhrase();
        }
        return "Unknown Status";
    }

    private void setBlockingEntityCollector(BlockingEntityCollector blockingEntityCollector) {
        this.blockingEntityCollector = blockingEntityCollector;
    }

    /**
     * Returns the future responsible for sending back the response.
     *
     * @return httpOutboundRespFuture.
     */
    public ServerConnectorFuture getHttpResponseFuture() {
        return this.httpOutboundRespFuture;
    }

    /**
     * Returns the future responsible for notifying the response status.
     *
     * @return httpOutboundRespStatusFuture.
     */
    public HttpResponseFuture getHttpOutboundRespStatusFuture() {
        return httpOutboundRespStatusFuture;
    }

    public HttpResponseFuture respond(HttpCarbonMessage httpCarbonMessage) throws ServerConnectorException {
        httpOutboundRespFuture.notifyHttpListener(httpCarbonMessage);
        return httpOutboundRespStatusFuture;
    }

    /**
     * Sends a push response message back to the client.
     *
     * @param httpCarbonMessage the push response message
     * @param pushPromise       the push promise associated with the push response message
     * @return HttpResponseFuture which gives the status of the operation
     * @throws ServerConnectorException if there is an error occurs while doing the operation
     */
    public HttpResponseFuture pushResponse(HttpCarbonMessage httpCarbonMessage, Http2PushPromise pushPromise)
            throws ServerConnectorException {
        httpOutboundRespFuture.notifyHttpListener(httpCarbonMessage, pushPromise);
        return httpOutboundRespStatusFuture;
    }

    /**
     * Sends a push promise message back to the client.
     *
     * @param pushPromise the push promise message
     * @return HttpResponseFuture which gives the status of the operation
     * @throws ServerConnectorException if there is an error occurs while doing the operation
     */
    public HttpResponseFuture pushPromise(Http2PushPromise pushPromise)
            throws ServerConnectorException {
        httpOutboundRespFuture.notifyHttpListener(pushPromise);
        return httpOutboundRespStatusFuture;
    }

    /**
     * Copy Message properties and transport headers.
     *
     * @return HttpCarbonMessage.
     */
    public HttpCarbonMessage cloneCarbonMessageWithOutData() {
        HttpCarbonMessage newCarbonMessage = getNewHttpCarbonMessage();

        Map<String, Object> propertiesMap = this.getProperties();
        propertiesMap.forEach(newCarbonMessage::setProperty);
        newCarbonMessage.setHttpStatusCode(this.getHttpStatusCode());
        newCarbonMessage.setHttpMethod(this.getHttpMethod());
        newCarbonMessage.setRequestUrl(this.getRequestUrl());
        newCarbonMessage.setHttpVersion(this.getHttpVersion());

        return newCarbonMessage;
    }

    private HttpCarbonMessage getNewHttpCarbonMessage() {
        HttpMessage newHttpMessage;
        HttpHeaders httpHeaders;
        if (this.httpMessage instanceof HttpRequest) {
            HttpRequest httpRequest = (HttpRequest) this.httpMessage;
            newHttpMessage = new DefaultHttpRequest(this.httpMessage.protocolVersion(),
                    ((HttpRequest) this.httpMessage).method(), httpRequest.uri());

            httpHeaders = new DefaultHttpHeaders();
            List<Map.Entry<String, String>> headerList = this.httpMessage.headers().entries();
            for (Map.Entry<String, String> entry : headerList) {
                httpHeaders.add(entry.getKey(), entry.getValue());
            }
        } else {
            HttpResponse httpResponse = (HttpResponse) this.httpMessage;
            newHttpMessage = new DefaultFullHttpResponse(this.httpMessage.protocolVersion(), httpResponse.status());

            httpHeaders = new DefaultHttpHeaders();
            List<Map.Entry<String, String>> headerList = this.httpMessage.headers().entries();
            for (Map.Entry<String, String> entry : headerList) {
                httpHeaders.add(entry.getKey(), entry.getValue());
            }
        }
        HttpCarbonMessage httpCarbonMessage = new HttpCarbonMessage(newHttpMessage);
        httpCarbonMessage.getHeaders().set(httpHeaders);
        return httpCarbonMessage;
    }

    /**
     * Wait till the entire payload is received. This is important to avoid data corruption.
     * Before a set a new set of payload, we need remove the existing ones.
     */
    public void waitAndReleaseAllEntities() {
        if (isBodyOwnedByMessageListener()) {
            waitForBodyToEnd();
        } else {
            blockingEntityCollector.waitAndReleaseAllEntities();
        }
        setContentReleased(true);
    }

    // Not synchronized: a content writer parked by back pressure can hold this message's monitor.
    private boolean isBodyOwnedByMessageListener() {
        MessageFuture future = messageFuture;
        return future != null && future.isMessageListenerSet();
    }

    // A message listener takes each chunk off the collector as it arrives, so waiting there would only time out.
    private void waitForBodyToEnd() {
        try {
            if (!bodyEnded.await(entityWaitTime, MILLISECONDS)) {
                LOG.warn("Timed out waiting for the inbound message body to be received");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void notifyBodyEnded() {
        bodyEnded.countDown();
    }

    public EntityCollector getBlockingEntityCollector() {
        return blockingEntityCollector;
    }

    /**
     * Gives the underling netty request message.
     * @return netty request message
     */
    public HttpRequest getNettyHttpRequest() {
        return (HttpRequest) this.httpMessage;
    }

    /**
     * Gives the underling netty response message.
     * @return netty response message
     */
    public HttpResponse getNettyHttpResponse() {
        return (HttpResponse) this.httpMessage;
    }

    public IOException getIoException() {
        return ioException;
    }

    public void setIoException(IOException ioException) {
        this.ioException = ioException;
        if (ioException != null) {
            notifyBodyEnded();
        }
    }

    public Http2MessageStateContext getHttp2MessageStateContext() {
        return http2MessageStateContext;
    }

    public void setHttp2MessageStateContext(Http2MessageStateContext http2MessageStateContext) {
        this.http2MessageStateContext = http2MessageStateContext;
    }

    public long getSequenceId() {
        return sequenceId;
    }

    public void setSequenceId(long sequenceId) {
        this.sequenceId = sequenceId;
    }

    public ChannelHandlerContext getSourceContext() {
        return sourceContext;
    }

    /**
     * Set the source context. This is needed only for pipelining and HTTP/1.1 throttling.
     *
     * @param sourceContext represent the source context
     */
    public void setSourceContext(ChannelHandlerContext sourceContext) {
        this.sourceContext = sourceContext;
    }

    public boolean isKeepAlive() {
        return keepAlive;
    }

    public void setKeepAlive(boolean keepAlive) {
        this.keepAlive = keepAlive;
    }

    public boolean isPipeliningEnabled() {
        return pipeliningEnabled;
    }

    public int getContentSize() {
        return contentSize.get();
    }

    public void setContentReleased(boolean contentReleased) {
        this.contentReleased = contentReleased;
    }

    public boolean isContentReleased() {
        return contentReleased;
    }

    /**
     * Can be used to detect if a request is expecting 100 continue.
     *
     * @return true if the request is expecting 100 continue
     */
    public boolean is100ContinueExpected() {
        return HttpUtil.is100ContinueExpected(httpMessage);
    }

    public void setPipeliningEnabled(boolean pipeliningEnabled) {
        this.pipeliningEnabled = pipeliningEnabled;
    }

    public HttpPipeliningFuture getPipeliningFuture() {
        return pipeliningFuture;
    }

    /**
     * Sets the pipelining future to the outbound response. This method's only usage is in ballerina side, hence it
     * should not be removed.
     *
     * @param pipeliningFuture Represents pipelining future which is used for binding pipelining listener
     */
    public void setPipeliningFuture(HttpPipeliningFuture pipeliningFuture) {
        this.pipeliningFuture = pipeliningFuture;
    }

    /**
     * Removes the content listener that is set for handling inbound throttling in case of HTTP/1.1. For HTTP/2, flow
     * control cannot be disabled (https://tools.ietf.org/html/rfc7540#page-23). To prevent HTTP/2 streams from
     * stalling, receiver must aggressively update the window size kept by the sender, hence listener should not be
     * removed for HTTP/2.
     */
    public void removeInboundContentListener() {
        contentObservable.notifyReadInterest();
        String httpVersion = this.getHttpVersion();
        if (Constants.HTTP_1_1_VERSION.equalsIgnoreCase(httpVersion)) {
            contentObservable.removeListener();
        }
    }

    /**
     * The passthrough(when message body is not built) status of the message.
     *
     * @return true if it is a passthrough.
     */
    public boolean isPassthrough() {
        return passthrough;
    }

    /**
     * This value is to be set when sending the message to the consumer without building/processing it in the
     * application layer.
     *
     * @param passthrough if the message is a passthrough.
     */
    public void setPassthrough(boolean passthrough) {
        this.passthrough = passthrough;
    }

    /**
     * @param targetContext The target handler context.
     */
    public void setTargetContext(ChannelHandlerContext targetContext) {
        this.targetContext = targetContext;
    }

    /**
     * @return the target handler context for this message.
     */
    public ChannelHandlerContext getTargetContext() {
        return targetContext;
    }

    /**
     * Returns the {@link FullHttpMessageFuture} which notifies {@link FullHttpMessageListener} when the complete
     * content of the {@link HttpCarbonMessage} is accumulated. Should never remove content listener for HTTP/2.
     *
     * @return the default implementation of the {@link FullHttpMessageFuture}.
     */
    public synchronized FullHttpMessageFuture getFullHttpCarbonMessage() {
        removeInboundContentListener();
        fullHttpMessageFuture = new DefaultFullHttpMessageFuture(this);
        if (contentFailure != null) {
            // The failure may have arrived before anyone asked for the full message, so replay it to the new future.
            fullHttpMessageFuture.notifyFailure(contentFailure);
        }
        return fullHttpMessageFuture;
    }

    /**
     * Sets the lastHttpContentArrived flag true upon the last HTTP content arrival and notifies the
     * {@link FullHttpMessageFuture} if available.
     */
    public synchronized void setLastHttpContentArrived() {
        this.lastHttpContentArrived = true;
        notifyBodyEnded();
        if (fullHttpMessageFuture != null) {
            fullHttpMessageFuture.notifySuccess();
        }
    }

    public synchronized boolean isLastHttpContentArrived() {
        return lastHttpContentArrived;
    }

    /**
     * Notifies {@link FullHttpMessageListener} if the content accumulation fails.
     *
     * @param exception of content accumulation
     */
    public synchronized void notifyContentFailure(Exception exception) {
        contentFailure = exception;
        notifyBodyEnded();
        if (getProperty(HttpConstants.WAIT_FOR_FULL_REQUEST) != null) {
            // The request was held back until its body completed, so the service will never read it.
            releaseQueuedContent(exception);
        }
        if (fullHttpMessageFuture != null) {
            fullHttpMessageFuture.notifyFailure(exception);
        }
    }

    public boolean isAccessedInNonInterceptorService() {
        return this.getProperty(HttpConstants.INTERCEPTOR_SERVICE) == null;
    }

    public boolean isInterceptorError() {
        return this.getProperty(HttpConstants.INTERCEPTOR_SERVICE_ERROR) != null;
    }

    public boolean isInterceptorInternalError() {
        return this.getProperty(HttpConstants.INTERNAL_ERROR) != null &&
                this.getProperty(HttpConstants.INTERCEPTOR_SERVICE_ERROR) != null;
    }

    public String getRequestInterceptorServiceState() {
        if (isInterceptorError()) {
            return HttpConstants.REQUEST_ERROR_INTERCEPTOR;
        }
        return HttpConstants.REQUEST_INTERCEPTOR;
    }

    public String getResponseInterceptorServiceState() {
        if (isInterceptorError()) {
            return HttpConstants.RESPONSE_ERROR_INTERCEPTOR;
        }
        return HttpConstants.RESPONSE_INTERCEPTOR;
    }

    public Listener getListener() {
        return this.contentObservable.getListener();
    }
}
