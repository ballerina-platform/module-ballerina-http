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

package io.ballerina.stdlib.http.transport.http2.frameleveltests.server;

import io.ballerina.stdlib.http.transport.contract.Constants;
import io.ballerina.stdlib.http.transport.contract.HttpConnectorListener;
import io.ballerina.stdlib.http.transport.contract.HttpWsConnectorFactory;
import io.ballerina.stdlib.http.transport.contract.ServerConnector;
import io.ballerina.stdlib.http.transport.contract.ServerConnectorFuture;
import io.ballerina.stdlib.http.transport.contract.config.ListenerConfiguration;
import io.ballerina.stdlib.http.transport.contract.exceptions.ServerConnectorException;
import io.ballerina.stdlib.http.transport.contractimpl.DefaultHttpWsConnectorFactory;
import io.ballerina.stdlib.http.transport.http2.frameleveltests.FrameLevelTestUtils;
import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.ballerina.stdlib.http.transport.message.HttpCarbonResponse;
import io.ballerina.stdlib.http.transport.util.TestUtil;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.DefaultHttpResponse;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.util.CharsetUtil;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

/**
 * Tests that a RST_STREAM from the client ends only that stream, and that the listener keeps serving the other
 * streams of the connection.
 */
public class Http2TcpClientRstStreamScenarioTest {

    private static final byte FRAME_TYPE_DATA = 0x0;
    private static final byte FRAME_TYPE_GO_AWAY = 0x7;
    private static final byte FLAG_END_STREAM = 0x1;
    private static final byte[] RST_STREAM_CANCEL_STREAM_03 = new byte[]{0x00, 0x00, 0x04, 0x03, 0x00, 0x00, 0x00,
            0x00, 0x03, 0x00, 0x00, 0x00, 0x08};

    private ServerConnector serverConnector;
    private HttpWsConnectorFactory connectorFactory;
    private final Map<String, String> bodies = new ConcurrentHashMap<>();
    private final CountDownLatch stream03Read = new CountDownLatch(1);

    @BeforeMethod
    public void setup() throws InterruptedException {
        connectorFactory = new DefaultHttpWsConnectorFactory();
        ListenerConfiguration listenerConfiguration = new ListenerConfiguration();
        listenerConfiguration.setPort(TestUtil.HTTP_SERVER_PORT);
        listenerConfiguration.setScheme(Constants.HTTP_SCHEME);
        listenerConfiguration.setVersion(Constants.HTTP_2_0);
        serverConnector = connectorFactory
                .createServerConnector(TestUtil.getDefaultServerBootstrapConfig(), listenerConfiguration);
        ServerConnectorFuture future = serverConnector.start();
        future.setHttpConnectorListener(new EchoListener());
        future.sync();
    }

    @Test(timeOut = 30000)
    public void testResetStreamKeepsConnectionServing() throws IOException, InterruptedException {
        try (Socket socket = new Socket("localhost", TestUtil.HTTP_SERVER_PORT)) {
            OutputStream out = socket.getOutputStream();
            startConnection(out);
            out.write(FrameLevelTestUtils.SERVER_HEADER_FRAME_STREAM_03);
            Thread.sleep(FrameLevelTestUtils.SLEEP_TIME);
            out.write(RST_STREAM_CANCEL_STREAM_03);
            Thread.sleep(FrameLevelTestUtils.SLEEP_TIME);
            out.write(FrameLevelTestUtils.SERVER_HEADER_FRAME_STREAM_05);
            out.write(FrameLevelTestUtils.DATA_FRAME_STREAM_05);

            ResponseFrames frames = readUntilStream05Ends(socket);
            assertFalse(frames.goAway, "The listener closed the connection for a reset of another stream");
            assertEquals(frames.stream05Body, FrameLevelTestUtils.DATA_VALUE_HELLO_WORLD_05);
        }
    }

    @Test(timeOut = 30000)
    public void testResetDuringUploadFailsOnlyThatBody() throws IOException, InterruptedException {
        try (Socket socket = new Socket("localhost", TestUtil.HTTP_SERVER_PORT)) {
            OutputStream out = socket.getOutputStream();
            startConnection(out);
            out.write(FrameLevelTestUtils.SERVER_HEADER_FRAME_STREAM_03);
            out.write(withoutEndStream(FrameLevelTestUtils.DATA_FRAME_STREAM_03));
            out.write(FrameLevelTestUtils.SERVER_HEADER_FRAME_STREAM_05);
            Thread.sleep(FrameLevelTestUtils.SLEEP_TIME);
            out.write(RST_STREAM_CANCEL_STREAM_03);
            Thread.sleep(FrameLevelTestUtils.SLEEP_TIME);
            out.write(FrameLevelTestUtils.DATA_FRAME_STREAM_05);

            assertTrue(stream03Read.await(10, TimeUnit.SECONDS), "The read of the reset upload never ended");
            assertEquals(bodies.get("3"),
                         "failed: " + Constants.REMOTE_CLIENT_SENT_RST_STREAM_WHILE_READING_INBOUND_REQUEST_BODY);
            ResponseFrames frames = readUntilStream05Ends(socket);
            assertFalse(frames.goAway, "The listener closed the connection for a reset of another stream");
            assertEquals(frames.stream05Body, FrameLevelTestUtils.DATA_VALUE_HELLO_WORLD_05);
        }
    }

    private static void startConnection(OutputStream out) throws IOException, InterruptedException {
        out.write(FrameLevelTestUtils.PREFACE_FRAME);
        out.write(FrameLevelTestUtils.SETTINGS_FRAME);
        Thread.sleep(FrameLevelTestUtils.SLEEP_TIME);
        out.write(FrameLevelTestUtils.SETTINGS_FRAME_WITH_ACK);
        Thread.sleep(FrameLevelTestUtils.SLEEP_TIME);
    }

    private static byte[] withoutEndStream(byte[] dataFrame) {
        byte[] frame = Arrays.copyOf(dataFrame, dataFrame.length);
        frame[4] = 0;
        return frame;
    }

    private static ResponseFrames readUntilStream05Ends(Socket socket) throws IOException {
        socket.setSoTimeout(5000);
        DataInputStream in = new DataInputStream(socket.getInputStream());
        ResponseFrames frames = new ResponseFrames();
        StringBuilder body = new StringBuilder();
        try {
            while (true) {
                byte[] header = new byte[9];
                in.readFully(header);
                int length = ((header[0] & 0xff) << 16) | ((header[1] & 0xff) << 8) | (header[2] & 0xff);
                byte type = header[3];
                byte flags = header[4];
                int streamId = ((header[5] & 0x7f) << 24) | ((header[6] & 0xff) << 16) | ((header[7] & 0xff) << 8)
                        | (header[8] & 0xff);
                byte[] payload = new byte[length];
                in.readFully(payload);
                if (type == FRAME_TYPE_GO_AWAY) {
                    frames.goAway = true;
                    return frames;
                }
                if (type == FRAME_TYPE_DATA && streamId == 5) {
                    body.append(new String(payload, StandardCharsets.UTF_8));
                    if ((flags & FLAG_END_STREAM) != 0) {
                        frames.stream05Body = body.toString();
                        return frames;
                    }
                }
            }
        } catch (SocketTimeoutException | EOFException e) {
            frames.goAway = frames.goAway || e instanceof EOFException;
            return frames;
        }
    }

    @AfterMethod(alwaysRun = true)
    public void cleanUp() throws InterruptedException {
        serverConnector.stop();
        connectorFactory.shutdown();
    }

    private static final class ResponseFrames {
        private boolean goAway;
        private String stream05Body;
    }

    /**
     * Echoes the request body, and records how the body of each stream ended.
     */
    private class EchoListener implements HttpConnectorListener {

        @Override
        public void onMessage(HttpCarbonMessage httpRequest) {
            Thread.startVirtualThread(() -> {
                String streamId = httpRequest.getHeader("x-http2-stream-id");
                StringBuilder body = new StringBuilder();
                while (true) {
                    HttpContent content = httpRequest.getHttpContent();
                    if (content == null) {
                        bodies.put(streamId, "timed out");
                        break;
                    }
                    if (content.decoderResult().isFailure()) {
                        bodies.put(streamId, "failed: " + content.decoderResult().cause().getMessage());
                        content.release();
                        break;
                    }
                    body.append(content.content().toString(CharsetUtil.UTF_8));
                    content.release();
                    if (content instanceof LastHttpContent) {
                        bodies.put(streamId, body.toString());
                        break;
                    }
                }
                if ("3".equals(streamId)) {
                    stream03Read.countDown();
                    return;
                }
                respond(httpRequest, body.toString());
            });
        }

        private void respond(HttpCarbonMessage httpRequest, String body) {
            HttpCarbonMessage httpResponse = new HttpCarbonResponse(new DefaultHttpResponse(
                    HttpVersion.HTTP_1_1, HttpResponseStatus.OK));
            httpResponse.setHttpStatusCode(HttpResponseStatus.OK.code());
            httpResponse.addHttpContent(new DefaultLastHttpContent(Unpooled.copiedBuffer(body, CharsetUtil.UTF_8)));
            try {
                httpRequest.respond(httpResponse);
            } catch (ServerConnectorException e) {
                bodies.put("respond", e.getMessage());
            }
        }

        @Override
        public void onError(Throwable throwable) {
        }
    }
}
