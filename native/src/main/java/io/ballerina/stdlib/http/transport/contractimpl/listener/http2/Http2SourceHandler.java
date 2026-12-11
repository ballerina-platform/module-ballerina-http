/*
 *  Copyright (c) 2018, WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
 *
 *  WSO2 Inc. licenses this file to you under the Apache License,
 *  Version 2.0 (the "License"); you may not use this file except
 *  in compliance with the License.
 *  You may obtain a copy of the License at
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

package io.ballerina.stdlib.http.transport.contractimpl.listener.http2;

import io.ballerina.stdlib.http.transport.contract.Constants;
import io.ballerina.stdlib.http.transport.contract.ServerConnectorFuture;
import io.ballerina.stdlib.http.transport.contract.exceptions.ServerConnectorException;
import io.ballerina.stdlib.http.transport.contractimpl.Http2OutboundRespListener;
import io.ballerina.stdlib.http.transport.contractimpl.common.states.Http2MessageStateContext;
import io.ballerina.stdlib.http.transport.contractimpl.listener.HttpServerChannelInitializer;
import io.ballerina.stdlib.http.transport.contractimpl.listener.states.http2.EntityBodyReceived;
import io.ballerina.stdlib.http.transport.contractimpl.listener.states.http2.ReceivingHeaders;
import io.ballerina.stdlib.http.transport.contractimpl.sender.http2.Http2DataEventListener;
import io.ballerina.stdlib.http.transport.message.Http2DataFrame;
import io.ballerina.stdlib.http.transport.message.Http2HeadersFrame;
import io.ballerina.stdlib.http.transport.message.Http2Reset;
import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.ballerina.stdlib.http.transport.message.HttpCarbonRequest;
import io.ballerina.stdlib.http.transport.message.ServerRemoteFlowControlListener;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.group.ChannelGroup;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpServerUpgradeHandler;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http2.Http2Connection;
import io.netty.handler.codec.http2.Http2ConnectionEncoder;
import io.netty.handler.codec.http2.Http2EventAdapter;
import io.netty.handler.codec.http2.Http2Exception;
import io.netty.handler.codec.http2.Http2RemoteFlowController;
import org.apache.commons.pool.impl.GenericObjectPool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import static io.ballerina.stdlib.http.transport.contract.Constants.ENDPOINT_TIMEOUT;
import static io.ballerina.stdlib.http.transport.contract.Constants.STREAM_ID_ONE;
import static io.ballerina.stdlib.http.transport.contractimpl.common.states.Http2StateUtil.notifyRequestListener;
import static io.ballerina.stdlib.http.transport.contractimpl.common.states.Http2StateUtil.setupCarbonRequest;

/**
 * {@code HTTP2SourceHandler} read the HTTP/2 binary frames sent from client through the channel.
 * <p>
 * This is also responsible for building the {@link HttpCarbonRequest} and forward to the listener
 * interested in request messages.
 */
public final class Http2SourceHandler extends ChannelInboundHandlerAdapter {
    private static final Logger LOG = LoggerFactory.getLogger(Http2SourceHandler.class);

    private Http2ServerChannel http2ServerChannel;
    private ChannelHandlerContext ctx;
    private ServerConnectorFuture serverConnectorFuture;
    private HttpServerChannelInitializer serverChannelInitializer;
    private Http2ConnectionEncoder encoder;
    private Http2Connection conn;
    private String interfaceId;
    private String serverName;
    private String remoteHost;
    private Map<String, GenericObjectPool> targetChannelPool; //Keeps only h1 target channels
    private ServerRemoteFlowControlListener serverRemoteFlowControlListener;
    private SocketAddress remoteAddress;
    private ChannelGroup allChannels;
    private ChannelGroup listenerChannels;
    private AtomicBoolean isStale = new AtomicBoolean(false);
    private volatile long timeSinceMarkedAsStale = 0;
    Http2SourceConnectionHandler sourceConnectionHandler;

    Http2SourceHandler(HttpServerChannelInitializer serverChannelInitializer, Http2ConnectionEncoder encoder,
                       String interfaceId, Http2Connection conn, ServerConnectorFuture serverConnectorFuture,
                       String serverName, ChannelGroup allChannels, ChannelGroup listenerChannels,
                       Http2SourceConnectionHandler sourceConnectionHandler) {
        this.serverChannelInitializer = serverChannelInitializer;
        this.encoder = encoder;
        this.interfaceId = interfaceId;
        this.serverConnectorFuture = serverConnectorFuture;
        this.conn = conn;
        this.serverName = serverName;
        this.targetChannelPool = new ConcurrentHashMap<>();
        this.allChannels = allChannels;
        this.listenerChannels = listenerChannels;
        this.http2ServerChannel = new Http2ServerChannel();
        setRemoteFlowController();
        setDataEventListeners();
        conn.addListener(new GoAwayListener());
        this.sourceConnectionHandler = sourceConnectionHandler;
    }

    private void setDataEventListeners() {
        long serverTimeout = serverChannelInitializer.getSocketIdleTimeout() <= 0 ? ENDPOINT_TIMEOUT :
                serverChannelInitializer.getSocketIdleTimeout();
        http2ServerChannel.addDataEventListener(Constants.IDLE_STATE_HANDLER,
                                                new Http2ServerTimeoutHandler(serverTimeout, http2ServerChannel,
                                                                              serverConnectorFuture, conn));
    }

    private void setRemoteFlowController() {
        Http2RemoteFlowController remoteFlowController = this.conn.remote().flowController();
        serverRemoteFlowControlListener = new ServerRemoteFlowControlListener(remoteFlowController);
        remoteFlowController.listener(serverRemoteFlowControlListener);
    }

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) throws Exception {
        super.handlerAdded(ctx);
        this.ctx = ctx;
        this.allChannels.add(ctx.channel());
        this.listenerChannels.add(ctx.channel());
        // Populate remote address
        this.remoteAddress = ctx.channel().remoteAddress();
        if (this.remoteAddress instanceof InetSocketAddress) {
            remoteHost = ((InetSocketAddress) this.remoteAddress).getAddress().toString();
            if (remoteHost.startsWith("/")) {
                remoteHost = remoteHost.substring(1);
            }
        }
    }

    /**
     * Handles the cleartext HTTP upgrade event.
     * <p>
     * If an upgrade occurred, message needs to be dispatched to
     * the correct service/resource and response should be delivered over stream 1
     * (the stream specifically reserved for cleartext HTTP upgrade).
     */
    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object evt) {
        if (evt instanceof HttpServerUpgradeHandler.UpgradeEvent) {
            FullHttpRequest upgradedRequest = ((HttpServerUpgradeHandler.UpgradeEvent) evt).upgradeRequest();

            // Construct new HTTP Request
            HttpRequest httpRequest = new DefaultHttpRequest(
                    new HttpVersion(Constants.HTTP_VERSION_2_0, true), upgradedRequest.method(),
                    upgradedRequest.uri(), upgradedRequest.headers());

            HttpCarbonRequest requestCarbonMessage = setupCarbonRequest(httpRequest, this, STREAM_ID_ONE);
            requestCarbonMessage.addHttpContent(new DefaultLastHttpContent(upgradedRequest.content()));
            requestCarbonMessage.setLastHttpContentArrived();
            InboundMessageHolder inboundMsgHolder = new InboundMessageHolder(requestCarbonMessage);
            if (requestCarbonMessage.getHttp2MessageStateContext() == null) {
                Http2MessageStateContext http2MessageStateContext = new Http2MessageStateContext();
                http2MessageStateContext.setListenerState(new EntityBodyReceived(http2MessageStateContext));
                requestCarbonMessage.setHttp2MessageStateContext(http2MessageStateContext);
            }
            http2ServerChannel.getStreamIdRequestMap().put(STREAM_ID_ONE, inboundMsgHolder);
            http2ServerChannel.getDataEventListeners()
                    .forEach(dataEventListener -> dataEventListener.onStreamInit(ctx, STREAM_ID_ONE));
            notifyRequestListener(this, inboundMsgHolder, STREAM_ID_ONE);
        }
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Http2Exception, ServerConnectorException {
        if (msg instanceof Http2HeadersFrame) {
            Http2HeadersFrame headersFrame = (Http2HeadersFrame) msg;
            Http2MessageStateContext http2MessageStateContext = new Http2MessageStateContext();
            http2MessageStateContext.setListenerState(new ReceivingHeaders(this, http2MessageStateContext));
            http2MessageStateContext.getListenerState().readInboundRequestHeaders(ctx, headersFrame);
        } else if (msg instanceof Http2DataFrame) {
            Http2DataFrame dataFrame = (Http2DataFrame) msg;
            int streamId = dataFrame.getStreamId();
            InboundMessageHolder inboundMessageHolder = http2ServerChannel.getInboundMessage(streamId);
            HttpCarbonMessage sourceReqCMsg = null;
            if (inboundMessageHolder != null) {
                sourceReqCMsg = inboundMessageHolder.getInboundMsg();
            }
            // CarbonMessage can be already removed from the map once the LastHttpContent is added because of receiving
            // a data frame when the outbound response is started to send. So, the data frames received after that
            // should be released.
            if (sourceReqCMsg == null) {
                dataFrame.getData().release();
            } else {
                sourceReqCMsg.getHttp2MessageStateContext().getListenerState().readInboundRequestBody(this, dataFrame);
            }
        } else if (msg instanceof Http2Reset reset) {
            onResetRead(reset.getStreamId());
        } else {
            ctx.fireChannelRead(msg);
        }
    }

    // A client's RST_STREAM ends only that stream; the other streams of the connection carry on.
    private void onResetRead(int streamId) {
        http2ServerChannel.getDataEventListeners().forEach(listener -> listener.onStreamReset(streamId));
        InboundMessageHolder inboundMessageHolder = http2ServerChannel.getStreamIdRequestMap().remove(streamId);
        if (inboundMessageHolder == null) {
            return;
        }
        Http2OutboundRespListener respListener = inboundMessageHolder.getHttp2OutboundRespListener();
        Http2MessageStateContext messageStateContext = inboundMessageHolder.getInboundMsg()
                .getHttp2MessageStateContext();
        if (messageStateContext != null) {
            messageStateContext.getListenerState().handleClientRstStream(respListener, streamId);
        }
        respListener.removeDefaultResponseWriter();
        respListener.removeBackPressureListener();
    }

    @Override
    public void channelActive(final ChannelHandlerContext ctx) {
        this.allChannels.add(ctx.channel());
        this.listenerChannels.add(ctx.channel());
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        if (LOG.isDebugEnabled()) {
            LOG.debug("Channel inactive event received in HTTP2SourceHandler");
        }
        destroy();
        closeTargetChannels();
        ctx.fireChannelInactive();
    }

    @Override
    public void channelUnregistered(ChannelHandlerContext ctx) {
        destroy();
        ctx.fireChannelUnregistered();
    }

    private void destroy() {
        // Handle channel close for all the streams in the connection.
        LOG.debug("Inbound request map size {}", http2ServerChannel.getStreamIdRequestMap().size());
        http2ServerChannel.getStreamIdRequestMap().forEach((streamId, inboundMessageHolder) -> {
            HttpCarbonMessage inboundMsg = inboundMessageHolder.getInboundMsg();
            LOG.debug("Listener state {}", inboundMsg.getHttp2MessageStateContext().getListenerState());
            inboundMsg.getHttp2MessageStateContext().getListenerState()
                    .handleAbruptChannelClosure(serverConnectorFuture, getChannelHandlerContext(),
                                                inboundMessageHolder.getHttp2OutboundRespListener(), streamId);
            inboundMessageHolder.getHttp2OutboundRespListener().removeDefaultResponseWriter();
            inboundMessageHolder.getHttp2OutboundRespListener().removeBackPressureListener();
        });
        http2ServerChannel.getDataEventListeners().forEach(Http2DataEventListener::destroy);
        http2ServerChannel.destroy();
    }

    private void closeTargetChannels() {
        targetChannelPool.forEach((hostPortKey, genericObjectPool) -> {
            try {
                targetChannelPool.remove(hostPortKey).close();
            } catch (Exception e) {
                LOG.error("Couldn't close target channel socket connections", e);
            }
        });
    }

    public Map<Integer, InboundMessageHolder> getStreamIdRequestMap() {
        return http2ServerChannel.getStreamIdRequestMap();
    }

    public ChannelHandlerContext getChannelHandlerContext() {
        return ctx;
    }

    public ServerConnectorFuture getServerConnectorFuture() {
        return serverConnectorFuture;
    }

    public HttpServerChannelInitializer getServerChannelInitializer() {
        return serverChannelInitializer;
    }

    public Http2ConnectionEncoder getEncoder() {
        return encoder;
    }

    public Http2Connection getConnection() {
        return conn;
    }

    public String getInterfaceId() {
        return interfaceId;
    }

    public String getServerName() {
        return serverName;
    }

    public String getRemoteHost() {
        return remoteHost;
    }
    public Map<String, GenericObjectPool> getTargetChannelPool() {
        return targetChannelPool;
    }

    public ChannelHandlerContext getInboundChannelContext() {
        return ctx;
    }

    public ServerRemoteFlowControlListener getServerRemoteFlowControlListener() {
        return serverRemoteFlowControlListener;
    }

    public Http2ServerChannel getHttp2ServerChannel() {
        return http2ServerChannel;
    }

    public SocketAddress getRemoteAddress() {
        return remoteAddress;
    }

    public void markAsStale() {
        isStale.set(true);
        serverChannelInitializer.addToStaleChannels(this);
        setTimeSinceMarkedAsStale(System.currentTimeMillis());
    }

    public void closeChannelAfterBecomingStale() {
        destroy();
        closeH2Connection();
    }

    private void closeH2Connection() {
        conn.close(getChannelHandlerContext().newPromise());
        try {
            this.sourceConnectionHandler.close(getChannelHandlerContext(), getChannelHandlerContext().newPromise());
        } catch (Exception e) {
            LOG.error("Exception occured while closing the connection,");
        }
    }

    void setTimeSinceMarkedAsStale(long timeSinceMarkedAsStale) {
        this.timeSinceMarkedAsStale = timeSinceMarkedAsStale;
    }

    public long getTimeSinceMarkedAsStale() {
        return timeSinceMarkedAsStale;
    }

    private class GoAwayListener extends Http2EventAdapter {

        @Override
        public void onGoAwayReceived(int lastStreamId, long errorCode, ByteBuf debugData) {
            if (isStale.get()) {
                return;
            }
            markAsStale();
            getStreamIdRequestMap().forEach((streamId, inboundMsg) -> {
                if (streamId > lastStreamId) {
                    http2ServerChannel.getDataEventListeners().forEach(dataEventListener ->
                            dataEventListener.onStreamClose(streamId));
                    Http2MessageStateContext messageStateContext = inboundMsg.getInboundMsg()
                            .getHttp2MessageStateContext();
                    if (messageStateContext != null) {
                        messageStateContext.getListenerState().handleClientGoAway(serverConnectorFuture,
                                getChannelHandlerContext(), inboundMsg.getHttp2OutboundRespListener(), streamId);
                    }
                }
            });
        }
    }
}
