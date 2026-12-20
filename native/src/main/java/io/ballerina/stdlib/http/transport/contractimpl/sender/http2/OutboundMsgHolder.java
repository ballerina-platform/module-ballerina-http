/*
 * Copyright (c) 2018, WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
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

package io.ballerina.stdlib.http.transport.contractimpl.sender.http2;

import io.ballerina.stdlib.http.transport.contract.HttpResponseFuture;
import io.ballerina.stdlib.http.transport.contractimpl.DefaultHttpResponseFuture;
import io.ballerina.stdlib.http.transport.message.BackPressureObservable;
import io.ballerina.stdlib.http.transport.message.DefaultBackPressureListener;
import io.ballerina.stdlib.http.transport.message.DefaultBackPressureObservable;
import io.ballerina.stdlib.http.transport.message.Http2PushPromise;
import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.ballerina.stdlib.http.transport.message.HttpCarbonResponse;

import java.io.IOException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

import static io.ballerina.stdlib.http.transport.contract.Constants.INBOUND_RESPONSE_ALREADY_RECEIVED;

/**
 * {@code OutboundMsgHolder} holds data related to a single outbound invocation.
 */
public class OutboundMsgHolder {

    // Outbound request HttpCarbonMessage
    private HttpCarbonMessage requestCarbonMessage;
    private BlockingQueue<Http2PushPromise> promises;
    private ConcurrentHashMap<Integer, HttpCarbonResponse> pushResponsesMap;
    private HttpCarbonResponse response;

    // Future which is used to notify the response listener upon response receive
    private HttpResponseFuture responseFuture;
    private Http2ClientChannel http2ClientChannel;

    private boolean allPromisesReceived = false;
    private long lastReadWriteTime;
    private boolean requestWritten;
    private boolean firstContentWritten;
    private AtomicBoolean streamWritable = new AtomicBoolean(true);
    private final AtomicBoolean streamTerminationNotified = new AtomicBoolean(false);
    private final BackPressureObservable backPressureObservable = new DefaultBackPressureObservable();
    private volatile boolean blockingWriter;
    private final AtomicBoolean requestEnded = new AtomicBoolean();

    public OutboundMsgHolder(HttpCarbonMessage httpOutboundRequest) {
        this.requestCarbonMessage = httpOutboundRequest;
        promises = new LinkedBlockingQueue<>();
        pushResponsesMap = new ConcurrentHashMap<>();
        responseFuture = new DefaultHttpResponseFuture(this);
    }

    public void setHttp2ClientChannel(Http2ClientChannel http2ClientChannel) {
        this.http2ClientChannel = http2ClientChannel;
    }

    /**
     * Claims the right to deliver the terminal outcome of this invocation. Several sources can observe a stream
     * ending abnormally - a received RST_STREAM, a GOAWAY, an idle timeout, a locally aborted stream - and the
     * caller must only be told once, by whichever of them detected it first.
     *
     * @return true if this caller is the one that should notify, false if someone else already has
     */
    public boolean claimStreamTermination() {
        return streamTerminationNotified.compareAndSet(false, true);
    }

    /**
     * Gets the outbound request {@code HttpCarbonMessage}.
     *
     * @return request HttpCarbonMessage
     */
    public HttpCarbonMessage getRequest() {
        return requestCarbonMessage;
    }

    /**
     * Gets the Future which is used to notify the response listener upon response receive.
     *
     * @return the Future used to notify the response listener
     */
    public HttpResponseFuture getResponseFuture() {
        return responseFuture;
    }

    /**
     * Gets the associated {@link Http2ClientChannel}.
     *
     * @return the associated Http2ClientChannel
     */
    public Http2ClientChannel getHttp2ClientChannel() {
        return http2ClientChannel;
    }

    /**
     * Adds a {@link Http2PushPromise} message.
     *
     * @param pushPromise push promise message
     */
    public void addPromise(Http2PushPromise pushPromise) {
        promises.add(pushPromise);
        responseFuture.notifyPromiseAvailability();
        responseFuture.notifyPushPromise();
    }

    /**
     * Adds a push response message.
     *
     * @param streamId     id of the stream in which the push response received
     * @param pushResponse push response message
     */
    public void addPushResponse(int streamId, HttpCarbonResponse pushResponse) {
        pushResponsesMap.put(streamId, pushResponse);
        responseFuture.notifyPushResponse(streamId, pushResponse);
    }

    /**
     * Checks whether all push promises received.
     *
     * @return whether all push promises received
     */
    public boolean isAllPromisesReceived() {
        return allPromisesReceived;
    }

    /**
     * Mark no push promises received.
     */
    public void markNoPromisesReceived() {
        allPromisesReceived = true;
        responseFuture.notifyPromiseAvailability();
    }

    /**
     * Gets a push response received over a particular stream.
     *
     * @param steamId id of the stream in which the push response is received
     * @return the push response
     */
    public HttpCarbonResponse getPushResponse(int steamId) {
        return pushResponsesMap.get(steamId);
    }

    /**
     * Gets the response {@code HttpCarbonResponse} message.
     *
     * @return the response {@code HttpCarbonResponse} message.
     */
    public HttpCarbonResponse getResponse() {
        return response;
    }

    /**
     * Sets the response {@code HttpCarbonResponse} message.
     *
     * @param response the {@code HttpCarbonResponse} message
     */
    public void setResponse(HttpCarbonResponse response) {
        this.response = response;
        allPromisesReceived = true;
        responseFuture.notifyPromiseAvailability();      // Response received so no more promises allowed
        responseFuture.notifyHttpListener(response);
    }

    /**
     * Checks whether a push promise exists.
     *
     * @return whether a push promise exists
     */
    public boolean hasPromise() {
        return !promises.isEmpty();
    }

    /**
     * Gets the next available push promise.
     *
     * @return next available push promise
     */
    public Http2PushPromise getNextPromise() {
        return promises.poll();
    }

    /**
     * Gets last read or write operation execution time.
     *
     * @return the last read or write operation execution time
     */
    long getLastReadWriteTime() {
        return lastReadWriteTime;
    }

    /**
     * Sets the last read or write operation execution time.
     *
     * @param lastReadWriteTime the last read or write operation execution time
     */
    void setLastReadWriteTime(long lastReadWriteTime) {
        this.lastReadWriteTime = lastReadWriteTime;
    }

    /**
     * Checks whether the request is written.
     *
     * @return whether the request is written
     */
    boolean isRequestWritten() {
        return requestWritten;
    }

    /**
     * Sets request is completely written.
     *
     * @param requestWritten whether request is written
     */
    public void setRequestWritten(boolean requestWritten) {
        this.requestWritten = requestWritten;
    }

    boolean isFirstContentWritten() {
        return firstContentWritten;
    }

    void setFirstContentWritten(boolean firstContentWritten) {
        this.firstContentWritten = firstContentWritten;
    }

    boolean isStreamWritable() {
        return streamWritable.get();
    }

    public void setStreamWritable(boolean streamWritable) {
        this.streamWritable.set(streamWritable);
    }

    public BackPressureObservable getBackPressureObservable() {
        return backPressureObservable;
    }

    /**
     * Marks the request as written by the application, which back pressure blocks. A passthrough request is written
     * by the inbound connection, which back pressure suspends instead.
     */
    void setBlockingWriter() {
        blockingWriter = true;
    }

    /**
     * Fails a request whose body is still being written by the application, so that its writer stops instead of
     * sending the rest of the body to a stream that has ended. Only the first call acts, and an error already set on
     * the request is kept. It must run before the caller learns the outcome: a retry resends the same message after
     * clearing its error, so a later call would fail the retry.
     *
     * @param reason why the stream ended
     */
    public void failUnfinishedRequest(String reason) {
        if (blockingWriter && !isRequestWritten() && requestEnded.compareAndSet(false, true)
                && requestCarbonMessage.getIoException() == null) {
            requestCarbonMessage.setIoException(new IOException(reason));
        }
    }

    /**
     * Fails and resumes a writer blocked on the stream's flow control once the stream is done. Netty reports no
     * writability change for a stream after it leaves the in-flight map, so nothing else would release the writer.
     * A stream that ended without an error had its response completed while the request was still being sent.
     */
    void resumeBlockedWriter() {
        if (backPressureObservable.getListener() instanceof DefaultBackPressureListener listener) {
            failUnfinishedRequest(INBOUND_RESPONSE_ALREADY_RECEIVED);
            setStreamWritable(true);
            listener.onWritable();
        }
    }

}
