/*
 * Copyright (c) 2026, WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
 *
 * WSO2 Inc. licenses this file to you under the Apache License,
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
package io.ballerina.stdlib.http.transport.util.server.initializers;

import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.util.ReferenceCountUtil;

import java.nio.charset.StandardCharsets;

/**
 * An initializer for an HTTP server whose response has a valid chunk followed by a chunk with a malformed size, so
 * that the decoder of the client fails the body itself. The bytes are written below the HTTP encoder, since the
 * encoder would otherwise frame them as valid chunks.
 */
public class MalformedChunkServerInitializer extends HttpServerInitializer {

    private static final String RESPONSE = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n"
            + "Transfer-Encoding: chunked\r\n\r\n"
            + "A\r\n0123456789\r\n"
            + "ZZZ-not-a-chunk-size\r\n";

    @Override
    protected void addBusinessLogicHandler(Channel channel) {
        channel.pipeline().addLast("handler", new MalformedChunkServerHandler());
    }

    private static class MalformedChunkServerHandler extends ChannelInboundHandlerAdapter {

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            try {
                if (msg instanceof LastHttpContent) {
                    ctx.pipeline().firstContext()
                            .writeAndFlush(Unpooled.copiedBuffer(RESPONSE, StandardCharsets.UTF_8))
                            .addListener(ChannelFutureListener.CLOSE);
                }
            } finally {
                ReferenceCountUtil.release(msg);
            }
        }
    }
}
