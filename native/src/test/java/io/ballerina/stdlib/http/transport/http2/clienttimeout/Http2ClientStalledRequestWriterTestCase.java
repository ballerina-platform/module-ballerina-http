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

package io.ballerina.stdlib.http.transport.http2.clienttimeout;

import io.ballerina.stdlib.http.transport.contract.Constants;
import io.ballerina.stdlib.http.transport.contract.HttpClientConnector;
import io.ballerina.stdlib.http.transport.contract.HttpConnectorListener;
import io.ballerina.stdlib.http.transport.contract.HttpResponseFuture;
import io.ballerina.stdlib.http.transport.contract.HttpWsConnectorFactory;
import io.ballerina.stdlib.http.transport.contract.ServerConnector;
import io.ballerina.stdlib.http.transport.contract.ServerConnectorFuture;
import io.ballerina.stdlib.http.transport.contract.config.ListenerConfiguration;
import io.ballerina.stdlib.http.transport.contractimpl.DefaultHttpWsConnectorFactory;
import io.ballerina.stdlib.http.transport.contractimpl.common.Util;
import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.ballerina.stdlib.http.transport.message.HttpCarbonResponse;
import io.ballerina.stdlib.http.transport.message.HttpMessageDataStreamer;
import io.ballerina.stdlib.http.transport.util.DefaultHttpConnectorListener;
import io.ballerina.stdlib.http.transport.util.TestUtil;
import io.ballerina.stdlib.http.transport.util.client.http2.MessageGenerator;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultHttpResponse;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static io.ballerina.stdlib.http.transport.util.Http2Util.getHttp2Client;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertTrue;

/**
 * Verifies that a request writer paused by the flow control of a backend that never reads the request body is
 * released and failed once the stream times out, instead of waiting for a writability change that never comes or
 * sending the rest of the body to the reset stream.
 */
public class Http2ClientStalledRequestWriterTestCase {

    private static final Logger LOG = LoggerFactory.getLogger(Http2ClientStalledRequestWriterTestCase.class);

    // Far larger than the backend's 64KB stream window, so the writer is paused well before the end.
    private static final int REQUEST_SIZE = 2 * 1024 * 1024;
    private static final int CHUNK_SIZE = 8 * 1024;
    private static final int SOCKET_IDLE_TIMEOUT = 2000;
    private static final double MAX_BACK_PRESSURE_STALL_SECONDS = 0.4;
    // The stream times out after SOCKET_IDLE_TIMEOUT + the stall cap, about 2.4s.
    private static final long WRITER_RELEASE_DEADLINE_MILLIS = 10000;
    private static final int TEST_TIME_OUT = 60000;
    private static final int CLEAN_UP_TIME_OUT = 60000;
    // Tells the backend to start a response before it stalls, so that the client is reading it when it times out.
    private static final String START_RESPONSE_HEADER = "x-start-response";

    private HttpClientConnector h2Client;
    private ServerConnector serverConnector;
    private HttpWsConnectorFactory connectorFactory;
    private volatile CountDownLatch requestReceived;
    private final AtomicReference<Throwable> writeFailure = new AtomicReference<>();
    private Thread writer;

    @BeforeClass
    public void setup() throws InterruptedException {
        Util.setMaxBackPressureStallTime(MAX_BACK_PRESSURE_STALL_SECONDS);

        connectorFactory = new DefaultHttpWsConnectorFactory();
        ListenerConfiguration listenerConfiguration = new ListenerConfiguration();
        listenerConfiguration.setPort(TestUtil.HTTP_SERVER_PORT);
        listenerConfiguration.setScheme(Constants.HTTP_SCHEME);
        listenerConfiguration.setVersion(Constants.HTTP_2_0);
        // Keep the backend out of the way, the client side timing is what is under test.
        listenerConfiguration.setSocketIdleTimeout(500000);
        serverConnector = connectorFactory
                .createServerConnector(TestUtil.getDefaultServerBootstrapConfig(), listenerConfiguration);
        ServerConnectorFuture future = serverConnector.start();
        // Never reads the request body nor responds, so the request's stream window stays closed.
        future.setHttpConnectorListener(new HttpConnectorListener() {
            @Override
            public void onMessage(HttpCarbonMessage httpRequest) {
                if (httpRequest.getHeader(START_RESPONSE_HEADER) != null) {
                    Thread.startVirtualThread(() -> startResponse(httpRequest));
                }
                requestReceived.countDown();
            }

            @Override
            public void onError(Throwable throwable) {
                LOG.debug("Backend listener error", throwable);
            }
        });
        future.sync();

        h2Client = getHttp2Client(connectorFactory, true, SOCKET_IDLE_TIMEOUT);
    }

    @Test(timeOut = TEST_TIME_OUT,
          description = "A writer paused on a stream whose backend stopped reading is released when it times out")
    public void testStalledWriterIsReleasedWhenTheStreamTimesOut() throws Exception {
        HttpCarbonMessage request = MessageGenerator.generateDelayedRequest(HttpMethod.POST);
        DefaultHttpConnectorListener listener = sendAndAwaitOutcome(request);

        Throwable error = listener.getHttpErrorMessage();
        assertNotNull(error, "Expected the request to time out");
        assertEquals(error.getMessage(), Constants.IDLE_TIMEOUT_TRIGGERED_WHILE_WRITING_OUTBOUND_REQUEST_BODY);
        assertWriterFailed();
    }

    @Test(timeOut = TEST_TIME_OUT,
          description = "A writer paused while its response is being read is failed when the stream times out")
    public void testStalledWriterIsFailedWhenTheStreamTimesOutWhileReadingTheResponse() throws Exception {
        HttpCarbonMessage request = MessageGenerator.generateDelayedRequest(HttpMethod.POST);
        request.setHeader(START_RESPONSE_HEADER, "true");
        DefaultHttpConnectorListener listener = sendAndAwaitOutcome(request);

        assertNotNull(listener.getHttpResponseMessage(), "Expected the response to start: "
                + listener.getHttpErrorMessage());
        assertWriterFailed();
    }

    private DefaultHttpConnectorListener sendAndAwaitOutcome(HttpCarbonMessage request) throws Exception {
        requestReceived = new CountDownLatch(1);
        writeFailure.set(null);
        CountDownLatch responseLatch = new CountDownLatch(1);
        DefaultHttpConnectorListener listener = new DefaultHttpConnectorListener(responseLatch);
        HttpResponseFuture responseFuture = h2Client.send(request);
        responseFuture.setHttpConnectorListener(listener);

        writer = Thread.ofVirtual().start(() -> {
            try (OutputStream outputStream = new HttpMessageDataStreamer(request).getOutputStream()) {
                byte[] chunk = new byte[CHUNK_SIZE];
                for (int written = 0; written < REQUEST_SIZE; written += CHUNK_SIZE) {
                    outputStream.write(chunk);
                }
            } catch (Throwable e) {
                writeFailure.set(e);
            }
        });

        assertTrue(requestReceived.await(TestUtil.HTTP2_RESPONSE_TIME_OUT, TimeUnit.SECONDS),
                   "The request did not reach the backend");
        assertTrue(responseLatch.await(TestUtil.HTTP2_RESPONSE_TIME_OUT, TimeUnit.SECONDS),
                   "The request got neither a response nor an error");
        return listener;
    }

    // A writer that is released without being failed sends the rest of the body to the reset stream and returns.
    private void assertWriterFailed() throws InterruptedException {
        writer.join(Duration.ofMillis(WRITER_RELEASE_DEADLINE_MILLIS));
        assertFalse(writer.isAlive(), "The writer is still paused after its stream timed out");
        assertNotNull(writeFailure.get(), "The writer should fail once its stream has timed out");
    }

    // Sends the response headers and a first chunk, then neither ends the response nor reads the request.
    private static void startResponse(HttpCarbonMessage httpRequest) {
        try {
            HttpCarbonMessage httpResponse = new HttpCarbonResponse(
                    new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK));
            httpResponse.setHttpStatusCode(HttpResponseStatus.OK.code());
            httpRequest.respond(httpResponse);
            httpResponse.addHttpContent(
                    new DefaultHttpContent(Unpooled.copiedBuffer("partial", StandardCharsets.UTF_8)));
        } catch (Exception e) {
            LOG.debug("Failed to start the response", e);
        }
    }

    // alwaysRun: setup() applies the shortened stall cap before it can fail, and that global setting must not leak
    // into later test classes.
    @AfterClass(alwaysRun = true, timeOut = CLEAN_UP_TIME_OUT)
    public void cleanUp() {
        Util.setMaxBackPressureStallTime(Util.DEFAULT_MAX_BACK_PRESSURE_STALL_TIME);
        if (h2Client != null) {
            h2Client.close();
        }
        if (serverConnector != null) {
            serverConnector.stop();
        }
        try {
            if (connectorFactory != null) {
                connectorFactory.shutdown();
            }
        } catch (InterruptedException e) {
            LOG.warn("Interrupted while waiting for HttpWsFactory to close");
        }
    }
}
