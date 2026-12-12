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

package io.ballerina.stdlib.http.testutils;

import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.ssl.ApplicationProtocolConfig;
import io.netty.handler.ssl.ApplicationProtocolNames;
import io.netty.handler.ssl.OpenSslContextOption;
import io.netty.handler.ssl.OpenSslSession;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.SslHandler;
import io.netty.handler.ssl.SslProvider;
import io.netty.handler.ssl.util.InsecureTrustManagerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.KeyManagerFactory;

import static io.netty.handler.codec.http.HttpHeaderNames.CONTENT_LENGTH;
import static io.netty.handler.codec.http.HttpHeaderNames.CONTENT_TYPE;
import static io.netty.handler.codec.http.HttpResponseStatus.OK;
import static io.netty.handler.codec.http.HttpVersion.HTTP_1_1;

/**
 * A TLS 1.3 client and server which support a fixed list of named groups and report the negotiated group. They use
 * BoringSSL, so the groups they support do not depend on the JDK.
 */
final class NamedGroupPeer {

    private static final int TIMEOUT_SECONDS = 15;
    private static final Map<Integer, RunningServer> SERVERS = new ConcurrentHashMap<>();

    private NamedGroupPeer() {}

    static String connect(int port, String[] groups) throws Exception {
        SslContext sslContext = configure(SslContextBuilder.forClient()
                .trustManager(InsecureTrustManagerFactory.INSTANCE).endpointIdentificationAlgorithm(null), groups);
        EventLoopGroup group = new NioEventLoopGroup(1);
        try {
            Channel channel = new Bootstrap().group(group).channel(NioSocketChannel.class)
                    .handler(new ChannelInitializer<SocketChannel>() {
                        @Override
                        protected void initChannel(SocketChannel socketChannel) {
                            socketChannel.pipeline().addLast(sslContext.newHandler(socketChannel.alloc()));
                        }
                    }).connect("localhost", port).sync().channel();
            SslHandler sslHandler = channel.pipeline().get(SslHandler.class);
            sslHandler.handshakeFuture().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            String negotiated = negotiatedGroup(sslHandler);
            channel.close().sync();
            return negotiated;
        } finally {
            group.shutdownGracefully(0, 1, TimeUnit.SECONDS);
        }
    }

    static void startServer(int port, String[] groups, String certOrKeystore, String keyOrPassword)
            throws Exception {
        SslContext sslContext = configure(serverBuilder(certOrKeystore, keyOrPassword), groups);
        EventLoopGroup group = new NioEventLoopGroup(1);
        RunningServer server = new RunningServer(group);
        try {
            new ServerBootstrap().group(group).channel(NioServerSocketChannel.class)
                    .childHandler(new ChannelInitializer<SocketChannel>() {
                        @Override
                        protected void initChannel(SocketChannel socketChannel) {
                            SslHandler sslHandler = sslContext.newHandler(socketChannel.alloc());
                            sslHandler.handshakeFuture().addListener(future -> server.handshake = future.isSuccess()
                                    ? negotiatedGroup(sslHandler) : future.cause().toString());
                            socketChannel.pipeline().addLast(sslHandler, new HttpServerCodec(),
                                    new HttpObjectAggregator(1024), new HelloHandler());
                        }
                    }).bind(port).sync();
            SERVERS.put(port, server);
        } catch (Exception e) {
            group.shutdownGracefully();
            throw e;
        }
    }

    static String stopServer(int port) throws InterruptedException {
        RunningServer server = SERVERS.remove(port);
        server.group.shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
        return server.handshake;
    }

    private static SslContextBuilder serverBuilder(String certOrKeystore, String keyOrPassword) throws Exception {
        if (!certOrKeystore.endsWith(".p12")) {
            return SslContextBuilder.forServer(new File(certOrKeystore), new File(keyOrPassword));
        }
        char[] password = keyOrPassword.toCharArray();
        KeyManagerFactory keyManagerFactory =
                KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagerFactory.init(KeyStore.getInstance(new File(certOrKeystore), password), password);
        return SslContextBuilder.forServer(keyManagerFactory);
    }

    private static SslContext configure(SslContextBuilder builder, String[] groups) throws IOException {
        return builder.sslProvider(SslProvider.OPENSSL).protocols("TLSv1.3")
                .option(OpenSslContextOption.GROUPS, groups)
                .applicationProtocolConfig(new ApplicationProtocolConfig(ApplicationProtocolConfig.Protocol.ALPN,
                        ApplicationProtocolConfig.SelectorFailureBehavior.NO_ADVERTISE,
                        ApplicationProtocolConfig.SelectedListenerFailureBehavior.ACCEPT,
                        ApplicationProtocolNames.HTTP_1_1))
                .build();
    }

    // BoringSSL spells the classical group X25519. The tests use the JSSE names.
    private static String negotiatedGroup(SslHandler sslHandler) {
        String group = ((OpenSslSession) sslHandler.engine().getSession()).getNamedGroup();
        return "X25519".equals(group) ? "x25519" : group;
    }

    private static final class HelloHandler extends SimpleChannelInboundHandler<FullHttpRequest> {

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, FullHttpRequest request) {
            byte[] body = "hello".getBytes(StandardCharsets.UTF_8);
            FullHttpResponse response = new DefaultFullHttpResponse(HTTP_1_1, OK, Unpooled.wrappedBuffer(body));
            response.headers().set(CONTENT_TYPE, "text/plain").setInt(CONTENT_LENGTH, body.length);
            ctx.writeAndFlush(response);
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            ctx.close();
        }
    }

    private static final class RunningServer {

        private final EventLoopGroup group;
        private volatile String handshake = "";

        private RunningServer(EventLoopGroup group) {
            this.group = group;
        }
    }
}
