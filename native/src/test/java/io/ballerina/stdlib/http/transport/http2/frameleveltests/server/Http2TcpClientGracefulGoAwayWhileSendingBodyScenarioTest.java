/*
 * Copyright (c) 2026, WSO2 LLC. (http://www.wso2.com) All Rights Reserved.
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
import io.ballerina.stdlib.http.transport.contract.HttpResponseFuture;
import io.ballerina.stdlib.http.transport.contract.HttpWsConnectorFactory;
import io.ballerina.stdlib.http.transport.contract.ServerConnector;
import io.ballerina.stdlib.http.transport.contract.ServerConnectorFuture;
import io.ballerina.stdlib.http.transport.contract.config.ListenerConfiguration;
import io.ballerina.stdlib.http.transport.contract.exceptions.ServerConnectorException;
import io.ballerina.stdlib.http.transport.contractimpl.DefaultHttpWsConnectorFactory;
import io.ballerina.stdlib.http.transport.http2.frameleveltests.FrameLevelTestUtils;
import io.ballerina.stdlib.http.transport.message.Http2PushPromise;
import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.ballerina.stdlib.http.transport.message.HttpCarbonResponse;
import io.ballerina.stdlib.http.transport.util.TestUtil;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultHttpResponse;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.handler.codec.http2.Http2Error;
import io.netty.util.CharsetUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;

/**
 * A client sends GOAWAY(last-stream-id 0, NO_ERROR) while its request or the response is in flight. The
 * last-stream-id refers to server-initiated streams, so the client's own stream must still complete (RFC 9113 section
 * 6.8). A push promise on that stream is refused without closing the connection.
 */
public class Http2TcpClientGracefulGoAwayWhileSendingBodyScenarioTest {

    private static final Logger LOGGER = LoggerFactory.getLogger(
            Http2TcpClientGracefulGoAwayWhileSendingBodyScenarioTest.class);
    private static final int STREAM_ID = 3;
    private static final byte FRAME_TYPE_DATA = 0x0;
    private static final byte FRAME_TYPE_RST_STREAM = 0x3;
    private static final byte FRAME_TYPE_GOAWAY = 0x7;
    private static final byte FLAG_END_STREAM = 0x1;
    private static final String FIRST_PART = "hello ";
    private static final String SECOND_PART = "world";

    private ServerConnector serverConnector;
    private HttpWsConnectorFactory connectorFactory;
    private volatile boolean pushBeforeResponding;
    private volatile CompletableFuture<String> serverReceivedBody;
    private volatile CompletableFuture<String> pushPromiseError;
    private volatile CompletableFuture<String> pushResponseError;
    private volatile CountDownLatch responseResumed;

    @BeforeClass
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

    @Test
    public void testClientStreamCompletesAfterGracefulClientGoAway() throws Exception {
        pushBeforeResponding = false;
        responseResumed = null;
        serverReceivedBody = new CompletableFuture<>();
        try (Socket socket = new Socket("localhost", TestUtil.HTTP_SERVER_PORT)) {
            String responseBody = sendRequestWithGoAwayInBody(socket);
            assertEquals(serverReceivedBody.get(10, TimeUnit.SECONDS), FIRST_PART + SECOND_PART);
            assertEquals(responseBody, FIRST_PART + SECOND_PART);
        }
    }

    @Test
    public void testPushPromiseRefusedAfterGracefulClientGoAway() throws Exception {
        pushBeforeResponding = true;
        responseResumed = null;
        serverReceivedBody = new CompletableFuture<>();
        pushPromiseError = new CompletableFuture<>();
        pushResponseError = new CompletableFuture<>();
        try (Socket socket = new Socket("localhost", TestUtil.HTTP_SERVER_PORT)) {
            String responseBody = sendRequestWithGoAwayInBody(socket);
            assertEquals(pushPromiseError.get(10, TimeUnit.SECONDS), Constants.PROMISED_STREAM_REJECTED_ERROR);
            assertEquals(pushResponseError.get(10, TimeUnit.SECONDS), Constants.PROMISED_STREAM_REJECTED_ERROR);
            assertEquals(responseBody, FIRST_PART + SECOND_PART);
        }
    }

    @Test
    public void testResponseCompletesAfterGracefulClientGoAwayWhileSendingResponse() throws Exception {
        pushBeforeResponding = false;
        responseResumed = new CountDownLatch(1);
        serverReceivedBody = new CompletableFuture<>();
        try (Socket socket = new Socket("localhost", TestUtil.HTTP_SERVER_PORT)) {
            socket.setSoTimeout(10000);
            OutputStream outputStream = socket.getOutputStream();
            sendPrefaceAndHeaders(outputStream);
            outputStream.write(dataFrame(FIRST_PART + SECOND_PART, true));
            outputStream.flush();
            DataInputStream inputStream = new DataInputStream(socket.getInputStream());
            StringBuilder responseBody = new StringBuilder();
            assertFalse(readNextDataFrame(inputStream, responseBody));
            outputStream.write(goAwayFrame(0, Http2Error.NO_ERROR.code()));
            outputStream.flush();
            Thread.sleep(FrameLevelTestUtils.SLEEP_TIME);
            responseResumed.countDown();
            readToEndOfStream(inputStream, responseBody);
            assertEquals(responseBody.toString(), FIRST_PART + SECOND_PART);
        }
    }

    private static String sendRequestWithGoAwayInBody(Socket socket) throws IOException, InterruptedException {
        socket.setSoTimeout(10000);
        OutputStream outputStream = socket.getOutputStream();
        sendPrefaceAndHeaders(outputStream);
        outputStream.write(dataFrame(FIRST_PART, false));
        Thread.sleep(FrameLevelTestUtils.SLEEP_TIME);
        outputStream.write(goAwayFrame(0, Http2Error.NO_ERROR.code()));
        Thread.sleep(FrameLevelTestUtils.SLEEP_TIME);
        outputStream.write(dataFrame(SECOND_PART, true));
        outputStream.flush();
        StringBuilder responseBody = new StringBuilder();
        readToEndOfStream(new DataInputStream(socket.getInputStream()), responseBody);
        return responseBody.toString();
    }

    private static void readToEndOfStream(DataInputStream in, StringBuilder body) throws IOException {
        boolean ended;
        do {
            ended = readNextDataFrame(in, body);
        } while (!ended);
    }

    private static void sendPrefaceAndHeaders(OutputStream outputStream) throws IOException, InterruptedException {
        outputStream.write(FrameLevelTestUtils.PREFACE_FRAME);
        outputStream.write(FrameLevelTestUtils.SETTINGS_FRAME);
        Thread.sleep(FrameLevelTestUtils.SLEEP_TIME);
        outputStream.write(FrameLevelTestUtils.SETTINGS_FRAME_WITH_ACK);
        Thread.sleep(FrameLevelTestUtils.SLEEP_TIME);
        outputStream.write(FrameLevelTestUtils.SERVER_HEADER_FRAME_STREAM_03);
    }

    private static byte[] dataFrame(String payload, boolean endStream) {
        byte[] data = payload.getBytes(StandardCharsets.UTF_8);
        return frame(FRAME_TYPE_DATA, endStream ? FLAG_END_STREAM : (byte) 0, STREAM_ID, data);
    }

    private static byte[] goAwayFrame(int lastStreamId, long errorCode) {
        byte[] payload = ByteBuffer.allocate(8).putInt(lastStreamId).putInt((int) errorCode).array();
        return frame(FRAME_TYPE_GOAWAY, (byte) 0, 0, payload);
    }

    private static byte[] frame(byte type, byte flags, int streamId, byte[] payload) {
        return ByteBuffer.allocate(9 + payload.length)
                .put((byte) (payload.length >>> 16)).put((byte) (payload.length >>> 8)).put((byte) payload.length)
                .put(type).put(flags).putInt(streamId).put(payload).array();
    }

    /**
     * Reads frames until the next DATA frame of the request stream, appends its payload, and returns whether it ended
     * the stream.
     */
    private static boolean readNextDataFrame(DataInputStream in, StringBuilder body) throws IOException {
        while (true) {
            int length = (in.readUnsignedByte() << 16) | (in.readUnsignedByte() << 8) | in.readUnsignedByte();
            byte type = in.readByte();
            byte flags = in.readByte();
            int streamId = in.readInt() & Integer.MAX_VALUE;
            byte[] payload = new byte[length];
            in.readFully(payload);
            if (streamId == STREAM_ID && type == FRAME_TYPE_RST_STREAM) {
                throw new IOException("Server reset the request stream");
            }
            if (streamId == STREAM_ID && type == FRAME_TYPE_DATA) {
                body.append(new String(payload, StandardCharsets.UTF_8));
                return (flags & FLAG_END_STREAM) != 0;
            }
        }
    }

    @AfterClass
    public void cleanUp() {
        serverConnector.stop();
        try {
            connectorFactory.shutdown();
        } catch (InterruptedException e) {
            LOGGER.warn("Interrupted while waiting for HttpWsFactory to close");
        }
    }

    private class EchoListener implements HttpConnectorListener {

        @Override
        public void onMessage(HttpCarbonMessage httpRequest) {
            Thread.startVirtualThread(() -> {
                StringBuilder body = new StringBuilder();
                HttpContent httpContent;
                do {
                    httpContent = httpRequest.getHttpContent();
                    if (httpContent.decoderResult().isFailure()) {
                        serverReceivedBody.completeExceptionally(httpContent.decoderResult().cause());
                        return;
                    }
                    body.append(httpContent.content().toString(CharsetUtil.UTF_8));
                    httpContent.release();
                } while (!(httpContent instanceof LastHttpContent));
                serverReceivedBody.complete(body.toString());
                try {
                    if (pushBeforeResponding) {
                        pushPromiseError.complete(tryPushPromise(httpRequest));
                    }
                    HttpCarbonMessage httpResponse = new HttpCarbonResponse(
                            new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK));
                    httpResponse.setHeader(HttpHeaderNames.CONTENT_TYPE.toString(), Constants.TEXT_PLAIN);
                    httpResponse.setHttpStatusCode(HttpResponseStatus.OK.code());
                    CountDownLatch resumed = responseResumed;
                    if (resumed == null) {
                        httpResponse.addHttpContent(new DefaultLastHttpContent(
                                Unpooled.copiedBuffer(body.toString(), CharsetUtil.UTF_8)));
                        httpRequest.respond(httpResponse);
                    } else {
                        httpRequest.respond(httpResponse);
                        httpResponse.addHttpContent(new DefaultHttpContent(
                                Unpooled.copiedBuffer(FIRST_PART, CharsetUtil.UTF_8)));
                        if (!resumed.await(10, TimeUnit.SECONDS)) {
                            return;
                        }
                        httpResponse.addHttpContent(new DefaultLastHttpContent(
                                Unpooled.copiedBuffer(SECOND_PART, CharsetUtil.UTF_8)));
                    }
                } catch (ServerConnectorException | InterruptedException e) {
                    LOGGER.error("Failed to send the response", e);
                }
            });
        }

        private String tryPushPromise(HttpCarbonMessage httpRequest)
                throws ServerConnectorException, InterruptedException {
            Http2PushPromise promise = new Http2PushPromise(Constants.HTTP_GET_METHOD, "/pushed");
            String promiseError = syncAndGetError(httpRequest.pushPromise(promise));
            HttpCarbonMessage pushResponse = new HttpCarbonResponse(
                    new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK));
            pushResponse.addHttpContent(new DefaultLastHttpContent());
            pushResponseError.complete(syncAndGetError(httpRequest.pushResponse(pushResponse, promise)));
            return promiseError;
        }

        private String syncAndGetError(HttpResponseFuture future) throws InterruptedException {
            future.sync();
            Throwable cause = future.getStatus().getCause();
            future.resetStatus();
            return cause == null ? "" : cause.getMessage();
        }

        @Override
        public void onError(Throwable throwable) {
        }
    }
}
