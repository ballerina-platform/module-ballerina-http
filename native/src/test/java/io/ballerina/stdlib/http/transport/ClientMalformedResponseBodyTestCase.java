/*
 * Copyright (c) 2026, WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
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

package io.ballerina.stdlib.http.transport;

import io.ballerina.stdlib.http.transport.contract.Constants;
import io.ballerina.stdlib.http.transport.contract.HttpClientConnector;
import io.ballerina.stdlib.http.transport.contract.HttpResponseFuture;
import io.ballerina.stdlib.http.transport.contract.HttpWsConnectorFactory;
import io.ballerina.stdlib.http.transport.contract.config.SenderConfiguration;
import io.ballerina.stdlib.http.transport.contract.exceptions.ServerConnectorException;
import io.ballerina.stdlib.http.transport.contractimpl.DefaultHttpWsConnectorFactory;
import io.ballerina.stdlib.http.transport.contractimpl.common.states.StateUtil;
import io.ballerina.stdlib.http.transport.message.FullHttpMessageListener;
import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.ballerina.stdlib.http.transport.util.BodyQueueProbe;
import io.ballerina.stdlib.http.transport.util.DefaultHttpConnectorListener;
import io.ballerina.stdlib.http.transport.util.TestUtil;
import io.ballerina.stdlib.http.transport.util.server.HttpServer;
import io.ballerina.stdlib.http.transport.util.server.initializers.MalformedChunkServerInitializer;
import io.netty.handler.codec.http.HttpContent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import java.util.HashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertTrue;

/**
 * Tests that a response body the decoder cannot parse, such as one with a malformed chunk, is reported as a failed
 * body and not delivered as a complete one, and that the data that arrived before it can be released.
 */
public class ClientMalformedResponseBodyTestCase {

    private static final Logger LOG = LoggerFactory.getLogger(ClientMalformedResponseBodyTestCase.class);

    private HttpServer httpServer;
    private HttpClientConnector httpClientConnector;
    private HttpWsConnectorFactory connectorFactory;

    @BeforeClass
    public void setup() {
        httpServer = TestUtil.startHTTPServer(TestUtil.HTTPS_SERVER_PORT, new MalformedChunkServerInitializer());
        connectorFactory = new DefaultHttpWsConnectorFactory();
        httpClientConnector = connectorFactory.createHttpClientConnector(new HashMap<>(), new SenderConfiguration());
    }

    @Test(description = "A body with a malformed chunk fails, and is not reported as complete")
    public void testMalformedChunkFailsTheBody() throws Exception {
        HttpCarbonMessage response = sendAndGetResponse();

        AtomicReference<Exception> failure = new AtomicReference<>();
        AtomicBoolean completed = new AtomicBoolean();
        CountDownLatch done = new CountDownLatch(1);
        response.getFullHttpCarbonMessage().addListener(new FullHttpMessageListener() {
            @Override
            public void onComplete(HttpCarbonMessage httpCarbonMessage) {
                completed.set(true);
                done.countDown();
            }

            @Override
            public void onError(Exception error) {
                failure.set(error);
                done.countDown();
            }
        });
        assertTrue(done.await(6, TimeUnit.SECONDS), "The response should have ended");
        assertFalse(completed.get(), "A malformed body must not be delivered as complete");
        assertNotNull(failure.get());
        assertTrue(failure.get().getMessage()
                        .startsWith(Constants.REMOTE_SERVER_SENT_MALFORMED_INBOUND_RESPONSE_BODY),
                   "Unexpected failure: " + failure.get().getMessage());
    }

    @Test(description = "With a release delay of zero, the data that arrived before the malformed chunk is released")
    public void testDataBeforeMalformedChunkIsReleased() throws Exception {
        StateUtil.setFailedBodyReleaseDelay(0);
        try {
            HttpCarbonMessage response = sendAndGetResponse();
            // Nothing reads or waits on the response, so only the release at the failure can free the data.
            assertTrue(BodyQueueProbe.awaitFailedAndReleased(response, 10000), "The data was not released");

            HttpContent first = response.getHttpContent();
            assertNotNull(first);
            assertTrue(first.decoderResult().isFailure(), "The unread chunk should have been released");
            assertEquals(first.content().readableBytes(), 0);
        } finally {
            StateUtil.setFailedBodyReleaseDelay(StateUtil.DEFAULT_FAILED_BODY_RELEASE_DELAY);
        }
    }

    private HttpCarbonMessage sendAndGetResponse() throws InterruptedException {
        HttpCarbonMessage msg = TestUtil.createHttpsPostReq(TestUtil.HTTPS_SERVER_PORT, "Test request body", "");

        CountDownLatch latch = new CountDownLatch(1);
        DefaultHttpConnectorListener listener = new DefaultHttpConnectorListener(latch);
        HttpResponseFuture responseFuture = httpClientConnector.send(msg);
        responseFuture.setHttpConnectorListener(listener);
        assertTrue(latch.await(6, TimeUnit.SECONDS), "No response received");

        HttpCarbonMessage response = listener.getHttpResponseMessage();
        assertNotNull(response);
        return response;
    }

    @AfterClass
    public void cleanUp() throws ServerConnectorException {
        try {
            httpServer.shutdown();
            connectorFactory.shutdown();
        } catch (InterruptedException e) {
            LOG.error("Failed to shutdown the test server");
        }
    }
}
