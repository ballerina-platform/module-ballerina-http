/*
 * Copyright (c) 2018, WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
 *
 * WSO2 Inc. licenses this file to you under the Apache License,
 * Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License.
 * You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package io.ballerina.stdlib.http.transport.contractimpl.common.states;

import io.ballerina.stdlib.http.api.HttpConstants;
import io.ballerina.stdlib.http.transport.contract.Constants;
import io.ballerina.stdlib.http.transport.contract.HttpResponseFuture;
import io.ballerina.stdlib.http.transport.contract.config.ChunkConfig;
import io.ballerina.stdlib.http.transport.contract.config.KeepAliveConfig;
import io.ballerina.stdlib.http.transport.contractimpl.HttpOutboundRespListener;
import io.ballerina.stdlib.http.transport.contractimpl.common.Util;
import io.ballerina.stdlib.http.transport.contractimpl.listener.states.ListenerReqRespStateManager;
import io.ballerina.stdlib.http.transport.contractimpl.listener.states.SendingHeaders;
import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.DecoderResult;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.ClosedChannelException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Utility functions for states.
 */
public class StateUtil {

    /**
     * Default of the {@code failedBodyReleaseDelay} configurable: a negative value never releases the chunks of a
     * failed message that nobody has read.
     */
    public static final double DEFAULT_FAILED_BODY_RELEASE_DELAY = -1;

    // In milliseconds. Negative never releases, zero releases when the failure is reported.
    private static volatile long failedBodyReleaseDelayMillis = toMillis(DEFAULT_FAILED_BODY_RELEASE_DELAY);

    /**
     * Sets the {@code failedBodyReleaseDelay} in seconds. Called once during module initialisation.
     *
     * @param seconds negative to never release, zero to release when the failure is reported, or the number of
     *                seconds after the failure at which the chunks nobody has read are released
     */
    public static void setFailedBodyReleaseDelay(double seconds) {
        failedBodyReleaseDelayMillis = toMillis(seconds);
    }

    private static long toMillis(double seconds) {
        // Double.compare orders -0.0 below 0.0, so a negative value that underflowed to -0.0 still disables.
        if (Double.compare(seconds, 0.0) < 0) {
            return -1L;
        }
        if (seconds == 0) {
            // Zero releases at failure, so it must not be clamped to the minimum of a positive delay.
            return 0L;
        }
        // A positive delay never rounds down to zero, which would mean releasing at once.
        return Math.max(1L, (long) Math.min(Math.ceil(seconds * 1000), (double) Long.MAX_VALUE / 2));
    }

    // Shared by every failed message, and a daemon so that it never keeps the process alive.
    private static final ScheduledThreadPoolExecutor FAILED_BODY_RELEASER = createFailedBodyReleaser();

    private static ScheduledThreadPoolExecutor createFailedBodyReleaser() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "http-failed-body-releaser");
            thread.setDaemon(true);
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }

    private static final Logger LOG = LoggerFactory.getLogger(StateUtil.class);

    public static final String ILLEGAL_STATE_ERROR = "is not a valid action of this state";
    public static final String CONNECTOR_NOTIFYING_ERROR =
            "Error while notifying error state to server-connector listener";

    private StateUtil() {
        //Hides implicit public constructor.
    }

    public static boolean checkChunkingCompatibility(String httpVersion, ChunkConfig chunkConfig) {
        return Util.isVersionCompatibleForChunking(httpVersion) || Util
                .shouldEnforceChunkingforHttpOneZero(chunkConfig, httpVersion);
    }

    public static void notifyIfHeaderWriteFailure(HttpResponseFuture httpResponseStatusFuture,
                                                  ChannelFuture outboundHeaderFuture, String errorMsg) {
        outboundHeaderFuture.addListener(writeOperationPromise -> {
            Throwable throwable = writeOperationPromise.cause();
            if (throwable != null) {
                if (throwable instanceof ClosedChannelException) {
                    throwable = new IOException(errorMsg);
                }
                httpResponseStatusFuture.notifyHttpListener(throwable);
            }
        });
    }

    public static ChannelFuture sendRequestTimeoutResponse(ChannelHandlerContext ctx, HttpResponseStatus status,
                                                           ByteBuf content, int length, float httpVersion,
                                                           String serverName) {
        HttpResponse outboundResponse;
        if (httpVersion == Constants.HTTP_1_0) {
            outboundResponse = new DefaultFullHttpResponse(HttpVersion.HTTP_1_0, status, content);
        } else {
            outboundResponse = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status, content);
        }

        outboundResponse.headers().set(HttpHeaderNames.CONTENT_LENGTH, length);
        if (length != 0) {
            outboundResponse.headers().set(HttpHeaderNames.CONTENT_TYPE, Constants.TEXT_PLAIN);
        }
        outboundResponse.headers().set(HttpHeaderNames.CONNECTION.toString(), Constants.CONNECTION_CLOSE);
        outboundResponse.headers().set(HttpHeaderNames.SERVER.toString(), serverName);
        return ctx.channel().writeAndFlush(outboundResponse);
    }

    public static void handleIncompleteInboundMessage(HttpCarbonMessage inboundRequestMsg, String errorMessage) {
        LastHttpContent lastHttpContent = new DefaultLastHttpContent();
        DecoderException exception = new DecoderException(errorMessage);
        lastHttpContent.setDecoderResult(DecoderResult.failure(exception));
        if (inboundRequestMsg != null) {
            try {
                inboundRequestMsg.addHttpContent(lastHttpContent);
            } catch (UncheckedIOException e) {
                // The body already failed with an I/O error, which rejects further content; the failure still counts.
                LOG.debug("Inbound message already failed: {}", e.getMessage());
            }
            inboundRequestMsg.notifyContentFailure(exception);
            scheduleReleaseOfUnreadContent(inboundRequestMsg);
        }
        LOG.warn(errorMessage);
    }

    /**
     * Frees the chunks of a failed message that nobody read, as the {@code failedBodyReleaseDelay} configurable asks.
     * By default nothing is released here, since the body may still be read as a stream and what arrived before the
     * failure stays readable. A response that is ignored, or a stream that is abandoned, then keeps its pooled
     * buffers. A reader that comes after the delay gets the failure instead of the data.
     */
    private static void scheduleReleaseOfUnreadContent(HttpCarbonMessage failedMsg) {
        long delay = failedBodyReleaseDelayMillis;
        if (delay < 0) {
            return;
        }
        if (delay == 0) {
            if (!failedMsg.isLastHttpContentArrived()) {
                failedMsg.releaseQueuedEntities();
            }
            return;
        }
        try {
            // A reader that starts on the body cancels this, so data being consumed or a replaced payload is never
            // released, and the message is not kept for the whole delay once it has been taken over.
            failedMsg.setPendingRelease(FAILED_BODY_RELEASER.schedule(
                    () -> releaseUnread(failedMsg), delay, TimeUnit.MILLISECONDS));
        } catch (RuntimeException e) {
            // Only possible if the scheduler was shut down, and then the buffers are left to the leak detector.
            LOG.debug("Could not schedule the release of a failed message: {}", e.getMessage());
        }
    }

    private static void releaseUnread(HttpCarbonMessage failedMsg) {
        if (failedMsg.isBodyEngaged() || failedMsg.isLastHttpContentArrived()) {
            return;
        }
        if (!failedMsg.tryReleaseUnreadEntities()) {
            // The collector is held by a reader or writer; try again rather than block the shared thread.
            try {
                FAILED_BODY_RELEASER.schedule(() -> releaseUnread(failedMsg), 100, TimeUnit.MILLISECONDS);
            } catch (RuntimeException e) {
                LOG.debug("Could not reschedule the release of a failed message: {}", e.getMessage());
            }
        }
    }

    /**
     * Reports an inbound request that failed part-way (the client went away or went idle). A request whose service
     * waits for the full payload has not been handed to the application yet, so nobody will ever read the chunks
     * queued for it, and they are released here. A request already handed over may be read as a stream, so what
     * arrived before the failure stays readable.
     *
     * @param inboundRequestMsg the request that failed
     * @param errorMessage      the failure reason
     */
    public static void handleIncompleteInboundRequest(HttpCarbonMessage inboundRequestMsg, String errorMessage) {
        if (inboundRequestMsg != null && inboundRequestMsg.getProperty(HttpConstants.WAIT_FOR_FULL_REQUEST) != null
                && !inboundRequestMsg.isLastHttpContentArrived()) {
            inboundRequestMsg.releaseQueuedEntities();
        }
        handleIncompleteInboundMessage(inboundRequestMsg, errorMessage);
    }

    /**
     * Checks whether the content is the failed end of a body that stopped part-way, as handleIncompleteInboundMessage
     * marks it. Forwarding it as a normal end would hand the receiver a truncated body as if it were complete.
     *
     * @param httpContent content of an outbound body
     * @return true if the body failed before it was complete
     */
    public static boolean isFailedBodyEnd(HttpContent httpContent) {
        return httpContent instanceof LastHttpContent && httpContent.decoderResult().isFailure();
    }

    public static void respondToIncompleteRequest(Channel channel, HttpOutboundRespListener outboundResponseListener,
                                                  ListenerReqRespStateManager listenerReqRespStateManager,
                                                  HttpCarbonMessage outboundResponseMsg, HttpContent httpContent,
                                                  String errorMsg) {
        // Response is processing, but inbound request is not completed yet. So removing the read interest
        channel.config().setAutoRead(false);
        if (outboundResponseListener.getInboundRequestMsg().getIoException() == null) {
            handleIncompleteInboundMessage(outboundResponseListener.getInboundRequestMsg(), errorMsg);
        }

        // It is an application error. Therefore connection needs to be closed once the response is sent.
        outboundResponseListener.setKeepAliveConfig(KeepAliveConfig.NEVER);
        listenerReqRespStateManager.state
                = new SendingHeaders(listenerReqRespStateManager, outboundResponseListener);
        listenerReqRespStateManager.writeOutboundResponseHeaders(outboundResponseMsg, httpContent);
    }

    // This method will create and add the trailer header by looking at the trailers lies in HttpCarbonMessage
    // httpTrailerHeaders attribute. It does not consider seperately injected trailers to the LastHttpContent through
    // netty's API. Dev should use HttpCarbonMessage.getTrailerHeaders() API to manipulate trailer. Otherwise header
    // should be manually added to avoid any trailer miss.
    public static void addTrailerHeaderIfPresent(HttpCarbonMessage outboundResponseMsg) {
        if (outboundResponseMsg.getTrailerHeaders().isEmpty()) {
            return;
        }
        List<String> names = new ArrayList<>();
        for (Map.Entry<String, String> header : outboundResponseMsg.getTrailerHeaders().entries()) {
            names.add(header.getKey());
        }
        String trailerHeaderValue = String.join(", ", names);
        outboundResponseMsg.setHeader(HttpHeaderNames.TRAILER.toString(), trailerHeaderValue);
    }

    /**
     * Populate inboound trailer of the response content to the HttpCarbonMessage and clear the trailer from the
     * HttpContent. Make sure dev adds the LHC to the content queue after this method invocation, to avoid concurrent
     * issues when accesssing trailers. Standard is to access to using HCM API.
     *
     * @param trailers    Represent the inbound trailing header
     * @param responseMsg Represent the newly created response message
     */
    public static void setInboundTrailersToNewMessage(HttpHeaders trailers, HttpCarbonMessage responseMsg) {
        if (trailers.isEmpty()) {
            return;
        }
        for (Map.Entry<String, String> header : trailers.entries()) {
            responseMsg.getTrailerHeaders().set(header.getKey(), header.getValue());
        }
        trailers.clear();
    }
}
