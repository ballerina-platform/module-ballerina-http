/*
 * Copyright (c) 2026, WSO2 LLC. (https://www.wso2.com).
 *
 * WSO2 LLC. licenses this file to you under the Apache License,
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

package io.ballerina.stdlib.http.transport.http2;

import io.ballerina.stdlib.http.transport.contract.Constants;
import io.ballerina.stdlib.http.transport.contract.HttpClientConnector;
import io.ballerina.stdlib.http.transport.http2.frameleveltests.FrameLevelTestUtils;
import io.ballerina.stdlib.http.transport.message.FullHttpMessageListener;
import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.ballerina.stdlib.http.transport.message.HttpCarbonRequest;
import io.ballerina.stdlib.http.transport.util.DefaultHttpConnectorListener;
import io.ballerina.stdlib.http.transport.util.TestUtil;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.handler.codec.http2.DefaultHttp2DataFrame;
import io.netty.handler.codec.http2.DefaultHttp2Headers;
import io.netty.handler.codec.http2.DefaultHttp2HeadersFrame;
import io.netty.handler.codec.http2.Http2Error;
import io.netty.handler.codec.http2.Http2FrameCodecBuilder;
import io.netty.handler.codec.http2.Http2HeadersFrame;
import io.netty.handler.codec.http2.Http2ResetFrame;
import io.netty.util.ReferenceCountUtil;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static io.ballerina.stdlib.http.transport.util.TestUtil.HTTP_SERVER_PORT;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

/**
 * Tests that discarding the body of an HTTP/2 response resets its stream, so the server stops sending it and the
 * connection window it held is returned, without the reset being reported as a failure.
 */
public class Http2DiscardedResponseResetTest {

    private static final String LARGE_PATH = "/large";
    private static final String SMALL_PATH = "/small";
    private static final int DATA_FRAME_SIZE = 16 * 1024;
    // Far more than the default 64 KB windows, so the unread response holds the connection's whole window.
    private static final int DATA_FRAMES = 64;

    private EventLoopGroup serverGroup;
    private Channel serverChannel;
    private HttpClientConnector client;

    @Test(timeOut = 60000)
    public void testDiscardResetsTheStreamAndKeepsTheConnectionUsable() throws Exception {
        LargeResponseBackend backend = startBackend();
        client = FrameLevelTestUtils.setupHttp2PriorKnowledgeClient();

        DefaultHttpConnectorListener largeListener = send(LARGE_PATH);
        HttpCarbonMessage large = largeListener.getHttpResponseMessage();
        assertTrue(backend.firstDataSent.await(10, TimeUnit.SECONDS), "The large body never started");

        assertTrue(large.discardUnreadBody());

        Http2ResetFrame reset = backend.reset.get(10, TimeUnit.SECONDS);
        assertEquals(reset.errorCode(), Http2Error.CANCEL.code());
        HttpContent end = large.getHttpContent();
        assertTrue(end instanceof LastHttpContent, "The discarded body must end");
        assertFalse(end.decoderResult().isFailure(), "The reset must not be reported as a failure");
        assertNull(largeListener.getHttpErrorMessage(), "The reset must not be reported as a failure");

        assertEquals(readBody(send(SMALL_PATH).getHttpResponseMessage()), "ok");
        assertEquals(backend.connections.get(), 1, "Both calls must share the connection");
        AtomicReference<Exception> failure = new AtomicReference<>();
        large.getFullHttpCarbonMessage().addListener(new FullHttpMessageListener() {
            @Override
            public void onComplete(HttpCarbonMessage httpCarbonMessage) {
            }

            @Override
            public void onError(Exception error) {
                failure.set(error);
            }
        });
        assertNull(failure.get(), "The closed stream must not be reported as a failure of the body");
    }

    private DefaultHttpConnectorListener send(String path) throws InterruptedException {
        CountDownLatch responded = new CountDownLatch(1);
        DefaultHttpConnectorListener listener = new DefaultHttpConnectorListener(responded);
        client.send(createRequest(path)).setHttpConnectorListener(listener);
        assertTrue(responded.await(10, TimeUnit.SECONDS), "No response for " + path);
        assertNotNull(listener.getHttpResponseMessage(), "Expected a response, got " + listener.getHttpErrorMessage());
        return listener;
    }

    private static String readBody(HttpCarbonMessage response) {
        StringBuilder body = new StringBuilder();
        while (true) {
            HttpContent content = response.getHttpContent();
            assertNotNull(content, "The body did not arrive");
            body.append(content.content().toString(StandardCharsets.UTF_8));
            content.release();
            if (content instanceof LastHttpContent) {
                return body.toString();
            }
        }
    }

    private static HttpCarbonMessage createRequest(String path) {
        HttpCarbonMessage request = new HttpCarbonRequest(new DefaultHttpRequest(HttpVersion.HTTP_1_1,
                                                                                 HttpMethod.GET, path));
        request.setHttpMethod(HttpMethod.GET.toString());
        request.setProperty(Constants.HTTP_HOST, TestUtil.TEST_HOST);
        request.setProperty(Constants.HTTP_PORT, HTTP_SERVER_PORT);
        request.setProperty(Constants.TO, path);
        request.setHeader(TestUtil.HOST, TestUtil.TEST_HOST + ":" + HTTP_SERVER_PORT);
        request.addHttpContent(new DefaultLastHttpContent());
        return request;
    }

    private LargeResponseBackend startBackend() throws InterruptedException {
        LargeResponseBackend backend = new LargeResponseBackend();
        serverGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        serverChannel = new ServerBootstrap()
                .group(serverGroup)
                .channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        backend.connections.incrementAndGet();
                        ch.pipeline().addLast(Http2FrameCodecBuilder.forServer().build(), backend.handler());
                    }
                })
                .bind(HTTP_SERVER_PORT).sync().channel();
        return backend;
    }

    @AfterMethod(alwaysRun = true)
    public void cleanUp() throws InterruptedException {
        if (client != null) {
            client.close();
        }
        if (serverChannel != null) {
            serverChannel.close().sync();
        }
        if (serverGroup != null) {
            serverGroup.shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
        }
    }

    /**
     * Answers {@code /large} with a body far larger than the flow-control windows, which it never ends, and
     * {@code /small} with a short body. Records the reset of a stream.
     */
    private static final class LargeResponseBackend {
        private final AtomicInteger connections = new AtomicInteger();
        private final CountDownLatch firstDataSent = new CountDownLatch(1);
        private final CompletableFuture<Http2ResetFrame> reset = new CompletableFuture<>();

        ChannelInboundHandlerAdapter handler() {
            return new ChannelInboundHandlerAdapter() {
                @Override
                public void channelRead(ChannelHandlerContext ctx, Object msg) {
                    if (msg instanceof Http2HeadersFrame headersFrame) {
                        respond(ctx, headersFrame);
                    } else if (msg instanceof Http2ResetFrame resetFrame) {
                        reset.complete(resetFrame);
                    } else {
                        ReferenceCountUtil.release(msg);
                    }
                }
            };
        }

        private void respond(ChannelHandlerContext ctx, Http2HeadersFrame request) {
        boolean large = LARGE_PATH.equals(request.headers().path().toString());
            ctx.write(new DefaultHttp2HeadersFrame(new DefaultHttp2Headers().status("200")).stream(request.stream()));
            if (!large) {
                ctx.writeAndFlush(new DefaultHttp2DataFrame(Unpooled.copiedBuffer("ok", StandardCharsets.UTF_8), true)
                                          .stream(request.stream()));
                return;
            }
            for (int i = 0; i < DATA_FRAMES; i++) {
                ctx.write(new DefaultHttp2DataFrame(Unpooled.wrappedBuffer(new byte[DATA_FRAME_SIZE]), false)
                                  .stream(request.stream()));
            }
            ctx.flush();
            firstDataSent.countDown();
        }
    }
}
