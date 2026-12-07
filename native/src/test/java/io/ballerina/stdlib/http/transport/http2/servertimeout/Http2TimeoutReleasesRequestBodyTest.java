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
package io.ballerina.stdlib.http.transport.http2.servertimeout;

import io.ballerina.stdlib.http.api.HttpConstants;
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
import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.ballerina.stdlib.http.transport.message.HttpConnectorUtil;
import io.ballerina.stdlib.http.transport.util.BodyQueueProbe;
import io.ballerina.stdlib.http.transport.util.TestUtil;
import io.ballerina.stdlib.http.transport.util.client.http2.MessageGenerator;
import io.ballerina.stdlib.http.transport.util.client.http2.MessageSender;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertTrue;

/**
 * Tests that the body chunks of an HTTP/2 request that times out while it is received are released when the
 * application waits for the full payload, which is the case for a service that binds the payload. Such a request is
 * never read, so nothing else would free the pooled buffers of its chunks.
 */
public class Http2TimeoutReleasesRequestBodyTest {
    private static final Logger LOG = LoggerFactory.getLogger(Http2TimeoutReleasesRequestBodyTest.class);

    private HttpClientConnector client;
    private ServerConnector serverConnector;
    private HttpWsConnectorFactory connectorFactory;
    private final AtomicReference<HttpCarbonMessage> receivedRequest = new AtomicReference<>();
    private final CountDownLatch requestReceived = new CountDownLatch(1);

    @BeforeClass
    public void setup() throws InterruptedException {
        connectorFactory = new DefaultHttpWsConnectorFactory();
        ListenerConfiguration listenerConfiguration = new ListenerConfiguration();
        listenerConfiguration.setPort(TestUtil.HTTP_SERVER_PORT);
        listenerConfiguration.setScheme(Constants.HTTP_SCHEME);
        listenerConfiguration.setVersion(Constants.HTTP_2_0);
        listenerConfiguration.setSocketIdleTimeout(1000);
        serverConnector = connectorFactory
                .createServerConnector(TestUtil.getDefaultServerBootstrapConfig(), listenerConfiguration);
        ServerConnectorFuture future = serverConnector.start();
        future.setHttpConnectorListener(new HttpConnectorListener() {
            @Override
            public void onMessage(HttpCarbonMessage httpRequest) {
                // As the dispatcher marks a service that binds the whole payload, and never reads the request
                httpRequest.setProperty(HttpConstants.WAIT_FOR_FULL_REQUEST, true);
                receivedRequest.set(httpRequest);
                requestReceived.countDown();
            }

            @Override
            public void onError(Throwable throwable) {
                LOG.error("Unexpected listener error", throwable);
            }
        });
        future.sync();

        SenderConfiguration senderConfiguration = new SenderConfiguration();
        senderConfiguration.setScheme(Constants.HTTP_SCHEME);
        senderConfiguration.setHttpVersion(Constants.HTTP_2_0);
        senderConfiguration.setForceHttp2(true);
        // Larger than the listener's timeout, so that the listener times out first
        senderConfiguration.setSocketIdleTimeout(500000);
        client = connectorFactory.createHttpClientConnector(
                HttpConnectorUtil.getTransportProperties(new TransportsConfiguration()), senderConfiguration);
    }

    @Test(timeOut = 60000)
    public void testChunksReleasedWhenTheRequestTimesOut() throws Exception {
        HttpCarbonMessage request = MessageGenerator.generateDelayedRequest(HttpMethod.POST);
        request.addHttpContent(new DefaultHttpContent(Unpooled.wrappedBuffer(
                "Content data part1".getBytes(StandardCharsets.UTF_8))));
        HttpCarbonMessage response = new MessageSender(client).sendMessage(request);
        assertNotNull(response);
        assertEquals(response.getHttpStatusCode().intValue(), HttpResponseStatus.REQUEST_TIMEOUT.code());

        assertTrue(requestReceived.await(6, TimeUnit.SECONDS), "The request should have reached the listener");
        HttpCarbonMessage received = receivedRequest.get();
        // The release runs when the timeout response has been written; wait for it without reading the body.
        assertTrue(BodyQueueProbe.awaitFailedAndReleased(received, 10000), "The data was not released");

        HttpContent first = received.getHttpContent();
        assertNotNull(first);
        assertTrue(first.decoderResult().isFailure(), "The queued body chunk should have been released");
        assertEquals(first.content().readableBytes(), 0);
        assertFalse(received.isContentReleased());
    }

    @AfterClass
    public void cleanUp() {
        client.close();
        serverConnector.stop();
        try {
            connectorFactory.shutdown();
        } catch (InterruptedException e) {
            LOG.warn("Interrupted while waiting for HttpWsFactory to close");
        }
    }
}
