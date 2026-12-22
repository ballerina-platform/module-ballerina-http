/*
 * Copyright (c) 2026, WSO2 LLC. (http://www.wso2.com).
 *
 * WSO2 LLC. licenses this file to you under the Apache License,
 * Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package io.ballerina.stdlib.http.transport.http2;

import io.ballerina.stdlib.http.transport.contentaware.listeners.EchoMessageListener;
import io.ballerina.stdlib.http.transport.contract.Constants;
import io.ballerina.stdlib.http.transport.contract.HttpClientConnector;
import io.ballerina.stdlib.http.transport.contract.HttpConnectorListener;
import io.ballerina.stdlib.http.transport.contract.HttpWsConnectorFactory;
import io.ballerina.stdlib.http.transport.contract.ServerConnector;
import io.ballerina.stdlib.http.transport.contract.ServerConnectorFuture;
import io.ballerina.stdlib.http.transport.contract.config.ListenerConfiguration;
import io.ballerina.stdlib.http.transport.contract.config.SenderConfiguration;
import io.ballerina.stdlib.http.transport.contract.config.TransportsConfiguration;
import io.ballerina.stdlib.http.transport.contractimpl.DefaultHttpWsConnectorFactory;
import io.ballerina.stdlib.http.transport.contractimpl.common.Util;
import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.ballerina.stdlib.http.transport.message.HttpConnectorUtil;
import io.ballerina.stdlib.http.transport.util.TestUtil;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.handler.codec.http2.DefaultHttp2Headers;
import io.netty.handler.codec.http2.Http2CodecUtil;
import io.netty.handler.codec.http2.Http2ConnectionEncoder;
import io.netty.handler.codec.http2.Http2ConnectionHandler;
import io.netty.handler.codec.http2.Http2ConnectionHandlerBuilder;
import io.netty.handler.codec.http2.Http2FrameAdapter;
import io.netty.handler.codec.http2.Http2Headers;
import io.netty.handler.codec.http2.Http2Settings;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static io.ballerina.stdlib.http.transport.util.TestUtil.HTTP_SERVER_PORT;
import static org.testng.Assert.assertEquals;

/**
 * Tests that the HTTP/2 client and listener size their connection-level receive window from the stream window and the
 * number of streams that can be open at once, so that a stream whose data is not consumed cannot starve the others.
 */
public class Http2ConnectionWindowTest {

    private static final int WINDOW_SIZE = 1024 * 1024;
    private static final int MAX_STREAMS = 4;
    private static final int STREAM_WINDOW = Http2CodecUtil.DEFAULT_WINDOW_SIZE;
    // Larger than a stream window, so a stream that is not consumed fills its whole window.
    private static final int BODY_SIZE = 4 * STREAM_WINDOW;

    private EventLoopGroup peerGroup;
    private Channel peerChannel;
    private HttpWsConnectorFactory connectorFactory;
    private HttpClientConnector client;
    private ServerConnector serverConnector;

    @Test
    public void testConnectionWindowSize() {
        assertEquals(Util.connectionWindowSize(STREAM_WINDOW, 100), 100 * STREAM_WINDOW);
        assertEquals(Util.connectionWindowSize(STREAM_WINDOW, 1), STREAM_WINDOW);
        assertEquals(Util.connectionWindowSize(STREAM_WINDOW, 0), STREAM_WINDOW);
        assertEquals(Util.connectionWindowSize(STREAM_WINDOW, -1), STREAM_WINDOW);
        assertEquals(Util.connectionWindowSize(STREAM_WINDOW, Integer.MAX_VALUE),
                     Http2CodecUtil.MAX_INITIAL_WINDOW_SIZE);
        assertEquals(Util.connectionWindowSize(Http2CodecUtil.MAX_INITIAL_WINDOW_SIZE, Integer.MAX_VALUE),
                     Http2CodecUtil.MAX_INITIAL_WINDOW_SIZE);
        assertEquals(Util.connectionWindowSize(0, 100), 0);
    }

    @Test(timeOut = 30000)
    public void testClientConnectionWindowCoversItsMaxActiveStreams() throws Exception {
        assertEquals(clientConnectionWindowUpdate(null), MAX_STREAMS * WINDOW_SIZE - STREAM_WINDOW);
    }

    @Test(timeOut = 30000)
    public void testClientConnectionWindowCoversOnlyTheStreamsTheServerAllows() throws Exception {
        assertEquals(clientConnectionWindowUpdate(2L), 2 * WINDOW_SIZE - STREAM_WINDOW);
    }

    @Test(timeOut = 30000)
    public void testListenerConnectionWindowCoversItsMaxActiveStreams() throws Exception {
        startListener(WINDOW_SIZE, new EchoMessageListener());

        CompletableFuture<Integer> connectionWindowUpdate = new CompletableFuture<>();
        connectPeer(new Http2ConnectionHandlerBuilder().server(false)
                            .frameListener(new ConnectionWindowUpdateRecorder(connectionWindowUpdate)).build());

        assertEquals(connectionWindowUpdate.get(10, TimeUnit.SECONDS).intValue(),
                     MAX_STREAMS * WINDOW_SIZE - STREAM_WINDOW);
    }

    @Test(timeOut = 30000)
    public void testUnconsumedResponseDoesNotBlockOtherStreams() throws Exception {
        AtomicInteger connections = new AtomicInteger();
        peerGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        peerChannel = new ServerBootstrap()
                .group(peerGroup)
                .channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        connections.incrementAndGet();
                        LargeResponseWriter writer = new LargeResponseWriter();
                        Http2ConnectionHandler handler = new Http2ConnectionHandlerBuilder().server(true)
                                .frameListener(writer).build();
                        writer.encoder = handler.encoder();
                        ch.pipeline().addLast(handler);
                    }
                })
                .bind(HTTP_SERVER_PORT).sync().channel();

        client = createClient(STREAM_WINDOW);
        HttpCarbonMessage unconsumed = sendAndGetResponse().get(10, TimeUnit.SECONDS);
        HttpCarbonMessage second = sendAndGetResponse().get(10, TimeUnit.SECONDS);

        CompletableFuture<Integer> secondBody = new CompletableFuture<>();
        Thread.startVirtualThread(() -> secondBody.complete(readBody(second)));
        assertEquals(secondBody.get(10, TimeUnit.SECONDS).intValue(), BODY_SIZE);
        assertEquals(connections.get(), 1, "Both calls must share one connection");
        assertEquals(unconsumed.getHttpStatusCode().intValue(), 200);
    }

    @Test(timeOut = 30000)
    public void testUnreadRequestDoesNotBlockOtherStreams() throws Exception {
        CompletableFuture<HttpCarbonMessage> heldRequest = new CompletableFuture<>();
        EchoMessageListener echo = new EchoMessageListener();
        startListener(STREAM_WINDOW, new HttpConnectorListener() {
            @Override
            public void onMessage(HttpCarbonMessage request) {
                if ("/hold".equals(request.getProperty(Constants.TO))) {
                    heldRequest.complete(request);
                } else {
                    echo.onMessage(request);
                }
            }

            @Override
            public void onError(Throwable throwable) {
            }
        });

        CompletableFuture<Integer> echoedBody = new CompletableFuture<>();
        Http2ConnectionHandler handler = new Http2ConnectionHandlerBuilder().server(false)
                .frameListener(new ResponseBodyCounter(3, echoedBody)).build();
        connectPeer(handler);

        postLargeBody(handler, 1, "/hold");
        heldRequest.get(10, TimeUnit.SECONDS);
        postLargeBody(handler, 3, "/echo");

        assertEquals(echoedBody.get(10, TimeUnit.SECONDS).intValue(), BODY_SIZE);
    }

    private int clientConnectionWindowUpdate(Long serverMaxConcurrentStreams) throws Exception {
        CompletableFuture<Integer> connectionWindowUpdate = new CompletableFuture<>();
        peerGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        peerChannel = new ServerBootstrap()
                .group(peerGroup)
                .channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        Http2ConnectionHandlerBuilder builder = new Http2ConnectionHandlerBuilder().server(true)
                                .frameListener(new ConnectionWindowUpdateRecorder(connectionWindowUpdate));
                        if (serverMaxConcurrentStreams != null) {
                            builder.initialSettings(Http2Settings.defaultSettings()
                                                            .maxConcurrentStreams(serverMaxConcurrentStreams));
                        }
                        ch.pipeline().addLast(builder.build());
                    }
                })
                .bind(HTTP_SERVER_PORT).sync().channel();

        client = createClient(WINDOW_SIZE);
        client.send(TestUtil.createHttpPostReq(HTTP_SERVER_PORT, "hello", "/"));
        return connectionWindowUpdate.get(10, TimeUnit.SECONDS);
    }

    private HttpClientConnector createClient(int windowSize) {
        connectorFactory = new DefaultHttpWsConnectorFactory();
        TransportsConfiguration transportsConfiguration = new TransportsConfiguration();
        SenderConfiguration senderConfiguration = HttpConnectorUtil.getSenderConfiguration(transportsConfiguration,
                                                                                           Constants.HTTP_SCHEME);
        senderConfiguration.setHttpVersion(Constants.HTTP_2_0);
        senderConfiguration.setForceHttp2(true);
        senderConfiguration.setHttp2InitialWindowSize(windowSize);
        senderConfiguration.getPoolConfiguration().setHttp2MaxActiveStreamsPerConnection(MAX_STREAMS);
        return connectorFactory.createHttpClientConnector(
                HttpConnectorUtil.getTransportProperties(transportsConfiguration), senderConfiguration);
    }

    private void startListener(int windowSize, HttpConnectorListener listener) throws InterruptedException {
        connectorFactory = new DefaultHttpWsConnectorFactory();
        ListenerConfiguration listenerConfiguration = new ListenerConfiguration();
        listenerConfiguration.setPort(HTTP_SERVER_PORT);
        listenerConfiguration.setScheme(Constants.HTTP_SCHEME);
        listenerConfiguration.setVersion(Constants.HTTP_2_0);
        listenerConfiguration.setHttp2InitialWindowSize(windowSize);
        listenerConfiguration.setHttp2MaxConcurrentStreams(MAX_STREAMS);
        serverConnector = connectorFactory.createServerConnector(TestUtil.getDefaultServerBootstrapConfig(),
                                                                 listenerConfiguration);
        ServerConnectorFuture serverConnectorFuture = serverConnector.start();
        serverConnectorFuture.setHttpConnectorListener(listener);
        serverConnectorFuture.sync();
    }

    private void connectPeer(Http2ConnectionHandler handler) throws InterruptedException {
        peerGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        peerChannel = new Bootstrap()
                .group(peerGroup)
                .channel(NioSocketChannel.class)
                .handler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        ch.pipeline().addLast(handler);
                    }
                })
                .connect(TestUtil.TEST_HOST, HTTP_SERVER_PORT).sync().channel();
    }

    private void postLargeBody(Http2ConnectionHandler handler, int streamId, String path) {
        peerChannel.eventLoop().execute(() -> {
            ChannelHandlerContext ctx = peerChannel.pipeline().context(handler);
            Http2Headers headers = new DefaultHttp2Headers().method("POST").path(path).scheme("http")
                    .authority(TestUtil.TEST_HOST + ":" + HTTP_SERVER_PORT);
            handler.encoder().writeHeaders(ctx, streamId, headers, 0, false, ctx.newPromise());
            handler.encoder().writeData(ctx, streamId, Unpooled.wrappedBuffer(new byte[BODY_SIZE]), 0, true,
                                        ctx.newPromise());
            // The handler's own flush writes the flow-controlled data; ctx.flush() would skip it.
            handler.flush(ctx);
        });
    }

    private CompletableFuture<HttpCarbonMessage> sendAndGetResponse() {
        CompletableFuture<HttpCarbonMessage> response = new CompletableFuture<>();
        client.send(TestUtil.createHttpPostReq(HTTP_SERVER_PORT, "hello", "/"))
                .setHttpConnectorListener(new HttpConnectorListener() {
                    @Override
                    public void onMessage(HttpCarbonMessage message) {
                        response.complete(message);
                    }

                    @Override
                    public void onError(Throwable throwable) {
                        response.completeExceptionally(throwable);
                    }
                });
        return response;
    }

    private static int readBody(HttpCarbonMessage message) {
        int size = 0;
        while (true) {
            HttpContent content = message.getHttpContent();
            size += content.content().readableBytes();
            content.release();
            if (content instanceof LastHttpContent) {
                return size;
            }
        }
    }

    @AfterMethod(alwaysRun = true)
    public void cleanUp() throws InterruptedException {
        if (client != null) {
            client.close();
            client = null;
        }
        if (serverConnector != null) {
            serverConnector.stop();
            serverConnector = null;
        }
        if (connectorFactory != null) {
            connectorFactory.shutdown();
            connectorFactory = null;
        }
        if (peerChannel != null) {
            peerChannel.close().sync();
            peerChannel = null;
        }
        if (peerGroup != null) {
            peerGroup.shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
            peerGroup = null;
        }
    }

    /**
     * Records the increment of the first WINDOW_UPDATE the peer receives on the connection stream.
     */
    private static final class ConnectionWindowUpdateRecorder extends Http2FrameAdapter {
        private final CompletableFuture<Integer> connectionWindowUpdate;

        ConnectionWindowUpdateRecorder(CompletableFuture<Integer> connectionWindowUpdate) {
            this.connectionWindowUpdate = connectionWindowUpdate;
        }

        @Override
        public void onWindowUpdateRead(ChannelHandlerContext ctx, int streamId, int windowSizeIncrement) {
            if (streamId == Http2CodecUtil.CONNECTION_STREAM_ID) {
                connectionWindowUpdate.complete(windowSizeIncrement);
            }
        }

        @Override
        public int onDataRead(ChannelHandlerContext ctx, int streamId, ByteBuf data, int padding,
                              boolean endOfStream) {
            return data.readableBytes() + padding;
        }

        @Override
        public void onHeadersRead(ChannelHandlerContext ctx, int streamId, Http2Headers headers, int padding,
                                  boolean endStream) {
            // The peer never answers; only the connection WINDOW_UPDATE matters to these tests.
        }
    }

    /**
     * Answers every request with a body larger than a stream window, sent as fast as the client's windows allow.
     */
    private static final class LargeResponseWriter extends Http2FrameAdapter {
        private Http2ConnectionEncoder encoder;

        @Override
        public void onHeadersRead(ChannelHandlerContext ctx, int streamId, Http2Headers headers, int padding,
                                  boolean endStream) {
            if (endStream) {
                respond(ctx, streamId);
            }
        }

        @Override
        public int onDataRead(ChannelHandlerContext ctx, int streamId, ByteBuf data, int padding,
                              boolean endOfStream) {
            if (endOfStream) {
                respond(ctx, streamId);
            }
            return data.readableBytes() + padding;
        }

        private void respond(ChannelHandlerContext ctx, int streamId) {
            encoder.writeHeaders(ctx, streamId, new DefaultHttp2Headers().status("200"), 0, false, ctx.newPromise());
            encoder.writeData(ctx, streamId, Unpooled.wrappedBuffer(new byte[BODY_SIZE]), 0, true, ctx.newPromise());
            ctx.flush();
        }
    }

    /**
     * Counts the response body of one stream and completes when that stream ends.
     */
    private static final class ResponseBodyCounter extends Http2FrameAdapter {
        private final int streamId;
        private final CompletableFuture<Integer> bodySize;
        private int received;

        ResponseBodyCounter(int streamId, CompletableFuture<Integer> bodySize) {
            this.streamId = streamId;
            this.bodySize = bodySize;
        }

        @Override
        public int onDataRead(ChannelHandlerContext ctx, int streamId, ByteBuf data, int padding,
                              boolean endOfStream) {
            if (streamId == this.streamId) {
                received += data.readableBytes();
                if (endOfStream) {
                    bodySize.complete(received);
                }
            }
            return data.readableBytes() + padding;
        }
    }
}
