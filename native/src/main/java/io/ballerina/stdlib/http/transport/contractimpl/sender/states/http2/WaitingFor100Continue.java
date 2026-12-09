/*
 * Copyright (c) 2019, WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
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

package io.ballerina.stdlib.http.transport.contractimpl.sender.states.http2;

import io.ballerina.stdlib.http.transport.contract.exceptions.ServerConnectorException;
import io.ballerina.stdlib.http.transport.contractimpl.common.states.Http2MessageStateContext;
import io.ballerina.stdlib.http.transport.contractimpl.sender.http2.Http2ClientChannel;
import io.ballerina.stdlib.http.transport.contractimpl.sender.http2.Http2ClientTimeoutHandler;
import io.ballerina.stdlib.http.transport.contractimpl.sender.http2.Http2DataEventListener;
import io.ballerina.stdlib.http.transport.contractimpl.sender.http2.Http2TargetHandler;
import io.ballerina.stdlib.http.transport.contractimpl.sender.http2.OutboundMsgHolder;
import io.ballerina.stdlib.http.transport.message.Http2DataFrame;
import io.ballerina.stdlib.http.transport.message.Http2HeadersFrame;
import io.ballerina.stdlib.http.transport.message.Http2PushPromise;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http2.Http2Exception;
import io.netty.handler.codec.http2.Http2Headers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledFuture;

import static io.ballerina.stdlib.http.transport.contract.Constants.REMOTE_SERVER_CLOSED_WHILE_READING_INBOUND_RESPONSE_HEADERS;
import static io.ballerina.stdlib.http.transport.contract.Constants.REMOTE_SERVER_SENT_GOAWAY_WHILE_READING_INBOUND_RESPONSE_HEADERS;
import static io.ballerina.stdlib.http.transport.contract.Constants.REMOTE_SERVER_SENT_RST_STREAM_WHILE_READING_INBOUND_RESPONSE_HEADERS;
import static io.ballerina.stdlib.http.transport.contract.Constants.STREAM_CLOSED_WHILE_READING_INBOUND_RESPONSE_HEADERS;
import static io.ballerina.stdlib.http.transport.contractimpl.common.states.StateUtil.handleIncompleteInboundMessage;

/**
 * A state for handling 100-continue requests.
 */
public class WaitingFor100Continue implements SenderState {
    private static final Logger LOG = LoggerFactory.getLogger(ReceivingHeaders.class);
    private final Http2MessageStateContext http2MessageStateContext;

    private final Http2TargetHandler http2TargetHandler;
    private final Http2ClientChannel http2ClientChannel;
    private final Http2TargetHandler.Http2RequestWriter http2RequestWriter;
    private final HttpContent httpContent;
    private List<HttpContent> cachedContent = new ArrayList<>();
    private boolean aborted;
    // Whether this state still holds the chunks, as opposed to having written or released them
    private boolean holdingContent = true;

    WaitingFor100Continue(Http2TargetHandler http2TargetHandler,
            Http2TargetHandler.Http2RequestWriter http2RequestWriter, HttpContent httpContent,
            ChannelHandlerContext ctx, int streamId, Http2MessageStateContext http2MessageStateContext) {
        this.http2TargetHandler = http2TargetHandler;
        this.http2RequestWriter = http2RequestWriter;
        this.http2ClientChannel = http2TargetHandler.getHttp2ClientChannel();
        this.httpContent = httpContent;
        this.http2MessageStateContext = http2MessageStateContext;
        http2RequestWriter.getOutboundMsgHolder().setHeldContentReleaser(this::releaseHeldContent);
        configTimeOut(ctx, streamId, true);
    }

    @Override
    public void writeOutboundRequestHeaders(ChannelHandlerContext ctx, HttpContent httpContent)
            throws Http2Exception {
        LOG.warn("writeOutboundRequestHeaders is not a dependant action of this state");
    }

    @Override
    public void writeOutboundRequestBody(ChannelHandlerContext ctx, HttpContent httpContent,
            Http2MessageStateContext http2MessageStateContext) throws Http2Exception {
        if (aborted) {
            httpContent.release();
            return;
        }
        cachedContent.add(httpContent);
    }

    /**
     * Releases the request chunks held back for the 100 Continue response, as an aborted call never writes them, and
     * releases any chunk that arrives afterwards. Must run on the event loop of the connection.
     */
    public final void releaseHeldContent() {
        if (aborted || !holdingContent) {
            return;
        }
        aborted = true;
        httpContent.release();
        for (HttpContent cachedHttpContent : cachedContent) {
            cachedHttpContent.release();
        }
        cachedContent.clear();
    }

    @Override
    public void readInboundResponseHeaders(ChannelHandlerContext ctx, Http2HeadersFrame http2HeadersFrame,
            OutboundMsgHolder outboundMsgHolder, boolean serverPush,
            Http2MessageStateContext http2MessageStateContext) throws Http2Exception {
        if (aborted) {
            return;
        }
        configTimeOut(ctx, http2HeadersFrame.getStreamId(), false);
        Http2Headers http2Headers = http2HeadersFrame.getHeaders();

        relinquishContent();
        if (HttpResponseStatus.CONTINUE.codeAsText().contentEquals(http2Headers.status())) {
            http2MessageStateContext.setSenderState(new SendingEntityBody(http2TargetHandler, http2RequestWriter));
            http2MessageStateContext.getSenderState()
                    .writeOutboundRequestBody(ctx, httpContent, http2MessageStateContext);
            for (HttpContent cachedHttpContent : cachedContent) {
                http2MessageStateContext.getSenderState()
                        .writeOutboundRequestBody(ctx, cachedHttpContent, http2MessageStateContext);
            }
        } else {
            for (HttpContent cachedHttpContent : cachedContent) {
                cachedHttpContent.release();
            }
            http2MessageStateContext.setSenderState(new ReceivingHeaders(http2TargetHandler, http2RequestWriter));
            http2MessageStateContext.getSenderState()
                    .readInboundResponseHeaders(ctx, http2HeadersFrame, outboundMsgHolder, serverPush,
                            http2MessageStateContext);
        }
    }

    // The chunks are written or released by now, so an abort has nothing left to release
    private void relinquishContent() {
        holdingContent = false;
        http2RequestWriter.getOutboundMsgHolder().setHeldContentReleaser(null);
    }

    private void configTimeOut(ChannelHandlerContext ctx, int streamId, boolean expectContinue) {
        List<Http2DataEventListener> eventListeners = http2ClientChannel.getDataEventListeners();
        Http2ClientTimeoutHandler timeoutHandler = (Http2ClientTimeoutHandler) eventListeners.get(0);
        ScheduledFuture<?> timerTask = timeoutHandler.getTimerTasks().get(streamId);
        if (timerTask != null) {
            timerTask.cancel(true);
        }
        if (expectContinue) {
            timeoutHandler.createTimerTask(ctx, streamId, http2ClientChannel.getSocketIdleTimeout() / 5, true);
        } else {
            timeoutHandler.createTimerTask(ctx, streamId, http2ClientChannel.getSocketIdleTimeout(), false);
        }
    }

    @Override
    public void readInboundResponseBody(ChannelHandlerContext ctx, Http2DataFrame http2DataFrame,
            OutboundMsgHolder outboundMsgHolder, boolean serverPush,
            Http2MessageStateContext http2MessageStateContext) {
        http2MessageStateContext.setSenderState(new ReceivingEntityBody(http2TargetHandler, http2RequestWriter));
        http2MessageStateContext.getSenderState()
                .readInboundResponseBody(ctx, http2DataFrame, outboundMsgHolder, serverPush, http2MessageStateContext);
    }

    @Override
    public void readInboundPromise(ChannelHandlerContext ctx, Http2PushPromise http2PushPromise,
            OutboundMsgHolder outboundMsgHolder) {
        LOG.warn("readInboundPromise is not a dependant action of this state");
    }

    @Override
    public void handleStreamTimeout(OutboundMsgHolder outboundMsgHolder, boolean serverPush,
            ChannelHandlerContext context, int streamId) throws Http2Exception {
        if (aborted) {
            return;
        }
        configTimeOut(context, streamId, false);
        relinquishContent();
        http2MessageStateContext.setSenderState(new SendingEntityBody(http2TargetHandler, http2RequestWriter));
        http2MessageStateContext.getSenderState()
                .writeOutboundRequestBody(context, httpContent, http2MessageStateContext);
        for (HttpContent cachedHttpContent : cachedContent) {
            http2MessageStateContext.getSenderState()
                    .writeOutboundRequestBody(context, cachedHttpContent, http2MessageStateContext);
        }
    }

    @Override
    public void handleConnectionClose(OutboundMsgHolder outboundMsgHolder) {
        handleIncompleteInboundMessage(outboundMsgHolder.getResponse(),
                REMOTE_SERVER_CLOSED_WHILE_READING_INBOUND_RESPONSE_HEADERS);
    }

    @Override
    public void handleServerGoAway(OutboundMsgHolder outboundMsgHolder) {
        outboundMsgHolder.getResponseFuture().notifyHttpListener(
                new ServerConnectorException(REMOTE_SERVER_SENT_GOAWAY_WHILE_READING_INBOUND_RESPONSE_HEADERS));
    }

    @Override
    public void handleRstStream(OutboundMsgHolder outboundMsgHolder) {
        outboundMsgHolder.getResponseFuture().notifyHttpListener(
                new ServerConnectorException(REMOTE_SERVER_SENT_RST_STREAM_WHILE_READING_INBOUND_RESPONSE_HEADERS));
    }

    @Override
    public void handleStreamClosedLocally(OutboundMsgHolder outboundMsgHolder) {
        outboundMsgHolder.getResponseFuture().notifyHttpListener(
                new ServerConnectorException(STREAM_CLOSED_WHILE_READING_INBOUND_RESPONSE_HEADERS));
    }
}
