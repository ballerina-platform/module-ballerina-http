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

package io.ballerina.stdlib.http.transport;

import io.ballerina.stdlib.http.api.HttpConstants;
import io.ballerina.stdlib.http.transport.contract.HttpConnectorListener;
import io.ballerina.stdlib.http.transport.contract.HttpWsConnectorFactory;
import io.ballerina.stdlib.http.transport.contract.ServerConnector;
import io.ballerina.stdlib.http.transport.contract.ServerConnectorFuture;
import io.ballerina.stdlib.http.transport.contract.config.ListenerConfiguration;
import io.ballerina.stdlib.http.transport.contract.config.ServerBootstrapConfiguration;
import io.ballerina.stdlib.http.transport.contractimpl.DefaultHttpWsConnectorFactory;
import io.ballerina.stdlib.http.transport.message.FullHttpMessageListener;
import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.ballerina.stdlib.http.transport.util.BodyQueueProbe;
import io.ballerina.stdlib.http.transport.util.TestUtil;
import io.netty.handler.codec.http.HttpContent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static io.ballerina.stdlib.http.transport.contract.Constants.REMOTE_CLIENT_CLOSED_WHILE_READING_INBOUND_REQUEST_BODY;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertTrue;

/**
 * Tests that the body chunks already received for a request are released when the request fails part-way, even if
 * the application never reads the request. The chunks are pooled buffers, so if they stayed queued and the message
 * was then dropped, the pooled memory would never be returned.
 */
public class ServerRequestBufferReleaseOnFailureTestCase {

    private static final Logger LOG = LoggerFactory.getLogger(ServerRequestBufferReleaseOnFailureTestCase.class);

    private ServerConnector serverConnector;
    private HttpWsConnectorFactory httpWsConnectorFactory;
    private final AtomicReference<HttpCarbonMessage> receivedRequest = new AtomicReference<>();
    private volatile CountDownLatch requestReceived = new CountDownLatch(1);
    private volatile boolean waitForFullRequest;

    @BeforeClass
    public void setUp() throws InterruptedException {
        ListenerConfiguration listenerConfiguration = new ListenerConfiguration();
        listenerConfiguration.setPort(TestUtil.SERVER_CONNECTOR_PORT);
        listenerConfiguration.setServerHeader(TestUtil.TEST_SERVER);

        httpWsConnectorFactory = new DefaultHttpWsConnectorFactory();
        serverConnector = httpWsConnectorFactory.createServerConnector(
                new ServerBootstrapConfiguration(new HashMap<>()), listenerConfiguration);
        ServerConnectorFuture serverConnectorFuture = serverConnector.start();
        // Keeps hold of the request and, like an application that returns an error without reading the payload,
        // never reads it.
        serverConnectorFuture.setHttpConnectorListener(new HttpConnectorListener() {
            @Override
            public void onMessage(HttpCarbonMessage httpRequest) {
                if (waitForFullRequest) {
                    // As the dispatcher marks a service that binds the whole payload
                    httpRequest.setProperty(HttpConstants.WAIT_FOR_FULL_REQUEST, true);
                }
                receivedRequest.set(httpRequest);
                requestReceived.countDown();
            }

            @Override
            public void onError(Throwable throwable) {
                LOG.error("Unexpected listener error", throwable);
            }
        });
        serverConnectorFuture.sync();
    }

    @Test(description = "Content queued before the client went away is released, and the failure is still reported")
    public void testQueuedContentReleasedWhenRequestBodyFails() throws Exception {
        // Declares a longer body than it sends and then drops the connection, so the request fails mid-body.
        Socket socket = new Socket(TestUtil.TEST_HOST, TestUtil.SERVER_CONNECTOR_PORT);
        OutputStream out = socket.getOutputStream();
        out.write(("POST / HTTP/1.1\r\nHost: localhost\r\nContent-Length: 16980\r\n\r\n"
                + TestUtil.smallEntity).getBytes(StandardCharsets.UTF_8));
        out.flush();

        assertTrue(requestReceived.await(6, TimeUnit.SECONDS), "The request should have reached the listener");
        HttpCarbonMessage request = receivedRequest.get();
        assertNotNull(request);
        // Let the body bytes reach the queue before the client goes away.
        assertTrue(BodyQueueProbe.awaitQueuedData(request, 10000), "The body should have reached the queue");
        socket.close();

        // Waiting for the failure through the full-message future does not consume anything from the queue.
        AtomicReference<Exception> failure = new AtomicReference<>();
        CountDownLatch failed = new CountDownLatch(1);
        request.getFullHttpCarbonMessage().addListener(new FullHttpMessageListener() {
            @Override
            public void onComplete(HttpCarbonMessage httpCarbonMessage) {
                failed.countDown();
            }

            @Override
            public void onError(Exception error) {
                failure.set(error);
                failed.countDown();
            }
        });
        assertTrue(failed.await(6, TimeUnit.SECONDS), "The request should have failed");
        assertNotNull(failure.get(), "The request should have failed, not completed");
        assertEquals(failure.get().getMessage(), REMOTE_CLIENT_CLOSED_WHILE_READING_INBOUND_REQUEST_BODY);

        // The bytes that arrived before the disconnect were queued. They must have been released and dropped, so
        // the first thing left to read is the failure marker, which carries no data.
        HttpContent first = request.getHttpContent();
        assertNotNull(first);
        assertTrue(first.decoderResult().isFailure(), "The queued body chunk should have been released");
        assertEquals(first.content().readableBytes(), 0);

        // Releasing must not be reported to the application as "content already released".
        assertFalse(request.isContentReleased());
    }

    @Test(description = "A request the application is still waiting to receive in full is released when it fails",
            dependsOnMethods = "testQueuedContentReleasedWhenRequestBodyFails")
    public void testQueuedContentReleasedForRequestNotYetHandedOver() throws Exception {
        waitForFullRequest = true;
        requestReceived = new CountDownLatch(1);
        Socket socket = new Socket(TestUtil.TEST_HOST, TestUtil.SERVER_CONNECTOR_PORT);
        try {
            OutputStream out = socket.getOutputStream();
            out.write(("POST / HTTP/1.1\r\nHost: localhost\r\nContent-Length: 16980\r\n\r\n"
                    + TestUtil.smallEntity).getBytes(StandardCharsets.UTF_8));
            out.flush();
            assertTrue(requestReceived.await(6, TimeUnit.SECONDS), "The request should have reached the listener");
            HttpCarbonMessage request = receivedRequest.get();
            assertTrue(BodyQueueProbe.awaitQueuedData(request, 10000), "The body should have reached the queue");
            socket.close();
            // Nothing reads or waits on this request, as it is never handed to the application until it is complete.
            assertTrue(BodyQueueProbe.awaitFailedAndReleased(request, 10000), "The data was not released");

            HttpContent first = request.getHttpContent();
            assertNotNull(first);
            assertTrue(first.decoderResult().isFailure(), "The queued body chunk should have been released");
            assertEquals(first.content().readableBytes(), 0);
            waitForFullRequest = false;
        } finally {
            socket.close();
            waitForFullRequest = false;
        }
    }

    @AfterClass
    public void cleanup() throws InterruptedException {
        serverConnector.stop();
        httpWsConnectorFactory.shutdown();
    }
}
