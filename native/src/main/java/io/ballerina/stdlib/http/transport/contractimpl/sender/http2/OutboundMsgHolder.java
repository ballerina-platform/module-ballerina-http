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

import io.ballerina.stdlib.http.transport.contract.CallExchange;
import io.ballerina.stdlib.http.transport.contract.HttpResponseFuture;
import io.ballerina.stdlib.http.transport.contractimpl.DefaultHttpResponseFuture;
import io.ballerina.stdlib.http.transport.message.BackPressureObservable;
import io.ballerina.stdlib.http.transport.message.DefaultBackPressureObservable;
import io.ballerina.stdlib.http.transport.message.Http2PushPromise;
import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.ballerina.stdlib.http.transport.message.HttpCarbonResponse;
import io.ballerina.stdlib.http.transport.message.StreamWritability;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * {@code OutboundMsgHolder} holds data related to a single outbound invocation.
 */
public class OutboundMsgHolder implements StreamWritability {

    // Outbound request HttpCarbonMessage
    private HttpCarbonMessage requestCarbonMessage;
    private BlockingQueue<Http2PushPromise> promises;
    private ConcurrentHashMap<Integer, HttpCarbonResponse> pushResponsesMap;
    private HttpCarbonResponse response;

    // Future which is used to notify the response listener upon response receive
    private HttpResponseFuture responseFuture;
    private Http2ClientChannel http2ClientChannel;

    private volatile boolean allPromisesReceived = false;
    private volatile long lastReadWriteTime;
    private volatile boolean requestWritten;
    private volatile boolean firstContentWritten;
    // Kept per invocation, as the request message is shared by the attempts of a call and by every use of a request
    // object: the exchange of this invocation, and the stream it opened
    private volatile CallExchange callExchange;
    private volatile int streamId;
    private volatile Runnable heldContentReleaser;
    private final AtomicBoolean streamReservationClaimed = new AtomicBoolean(false);
    private AtomicBoolean streamWritable = new AtomicBoolean(true);
    private final AtomicBoolean streamTerminationNotified = new AtomicBoolean(false);
    private final BackPressureObservable backPressureObservable = new DefaultBackPressureObservable();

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
     * Claims the stream slot the connection reserved for this invocation. Whoever claims it is responsible for it:
     * the writer that opens the stream, or an abort that comes before any stream is opened and gives the slot back.
     *
     * @return true if this caller claimed it, false if it was claimed already
     */
    public boolean claimStreamReservation() {
        return streamReservationClaimed.compareAndSet(false, true);
    }

    /**
     * Gets the exchange of this invocation.
     *
     * @return the exchange, or {@code null} if the invocation has no deadline and cannot be cancelled
     */
    public CallExchange getCallExchange() {
        return callExchange;
    }

    public void setCallExchange(CallExchange callExchange) {
        this.callExchange = callExchange;
    }

    /**
     * Gets the id of the stream the request of this invocation is written on.
     *
     * @return the stream id, or zero if no stream has been opened
     */
    int getStreamId() {
        return streamId;
    }

    void setStreamId(int streamId) {
        this.streamId = streamId;
    }

    /**
     * Sets what releases the request chunks the stream of this invocation holds back for the 100 Continue response.
     * It is kept here, not read from the state of the request, as a request that is sent again replaces that state.
     *
     * @param heldContentReleaser the releaser of this invocation's held chunks
     */
    public void setHeldContentReleaser(Runnable heldContentReleaser) {
        this.heldContentReleaser = heldContentReleaser;
    }

    Runnable getHeldContentReleaser() {
        return heldContentReleaser;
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

    @Override
    public boolean isStreamWritable() {
        return streamWritable.get();
    }

    @Override
    public void setStreamWritable(boolean streamWritable) {
        this.streamWritable.set(streamWritable);
    }

    public BackPressureObservable getBackPressureObservable() {
        return backPressureObservable;
    }
}
