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

package io.ballerina.stdlib.http.transport;

import io.ballerina.stdlib.http.transport.contract.Constants;
import io.ballerina.stdlib.http.transport.contract.HttpClientConnector;
import io.ballerina.stdlib.http.transport.contract.HttpWsConnectorFactory;
import io.ballerina.stdlib.http.transport.contract.config.SenderConfiguration;
import io.ballerina.stdlib.http.transport.contractimpl.DefaultHttpWsConnectorFactory;
import io.ballerina.stdlib.http.transport.message.FullHttpMessageListener;
import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.ballerina.stdlib.http.transport.message.HttpMessageDataStreamer;
import io.ballerina.stdlib.http.transport.util.DefaultHttpConnectorListener;
import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertTrue;

/**
 * A backend that closes the connection part-way through a response body, received by the real client connector. The
 * pooled buffers of what arrived must be released when the body is read as a whole, as json, xml, string and byte[]
 * payloads are, and must stay readable for a stream reader.
 */
public class ClientTruncatedResponseBodyReleaseTestCase {

    private static final int DECLARED_LENGTH = 1024 * 1024;
    private static final int SENT_LENGTH = 256 * 1024;

    private HttpWsConnectorFactory connectorFactory;
    private HttpClientConnector clientConnector;

    @BeforeClass
    public void setup() {
        connectorFactory = new DefaultHttpWsConnectorFactory();
        clientConnector = connectorFactory.createHttpClientConnector(new HashMap<>(), new SenderConfiguration());
    }

    @Test(timeOut = 30000)
    public void testWholeBodyReadReleasesReceivedBuffers() throws Exception {
        try (TruncatingBackend backend = new TruncatingBackend()) {
            HttpCarbonMessage response = send(backend.port());
            List<ByteBuf> received = awaitQueuedBody(response);

            AtomicReference<Exception> failure = new AtomicReference<>();
            AtomicBoolean completed = new AtomicBoolean();
            List<Integer> refCountsAtFailure = new ArrayList<>();
            List<Integer> refCountsAfterRelease = new ArrayList<>();
            CountDownLatch ended = new CountDownLatch(1);
            response.getFullHttpCarbonMessage().addListener(new FullHttpMessageListener() {
                @Override
                public void onComplete(HttpCarbonMessage httpCarbonMessage) {
                    completed.set(true);
                    ended.countDown();
                }

                @Override
                public void onError(Exception error) {
                    for (ByteBuf buffer : received) {
                        refCountsAtFailure.add(buffer.refCnt());
                    }
                    // Releases as the real consumer does, then reads on the event loop before a slice is recycled.
                    response.releaseQueuedContent(error);
                    for (ByteBuf buffer : received) {
                        refCountsAfterRelease.add(buffer.refCnt());
                    }
                    failure.set(error);
                    ended.countDown();
                }
            });
            backend.cut();

            assertTrue(ended.await(10, TimeUnit.SECONDS), "The truncated body was not reported");
            assertFalse(completed.get(), "A truncated body must not complete");
            assertEquals(failure.get().getMessage(),
                         Constants.REMOTE_SERVER_CLOSED_WHILE_READING_INBOUND_RESPONSE_BODY);
            assertEquals(refCountsAtFailure.size(), received.size());
            for (int refCount : refCountsAtFailure) {
                assertTrue(refCount > 0, "The transport must leave the release to the consumer");
            }
            assertEquals(refCountsAfterRelease.size(), received.size());
            for (int refCount : refCountsAfterRelease) {
                assertEquals(refCount, 0, "A received body buffer was not returned to the pool");
            }
        }
    }

    @Test(timeOut = 30000)
    public void testStreamReaderGetsReceivedDataThenFailure() throws Exception {
        try (TruncatingBackend backend = new TruncatingBackend()) {
            HttpCarbonMessage response = send(backend.port());
            awaitQueuedBody(response);
            backend.cut();

            InputStream body = new HttpMessageDataStreamer(response).getInputStream();
            int read = 0;
            DecoderException error = null;
            try {
                while (body.read() != -1) {
                    read++;
                }
            } catch (DecoderException e) {
                error = e;
            } finally {
                body.close();
            }
            assertEquals(read, SENT_LENGTH);
            assertNotNull(error, "The stream reader must get the failure after the data");
            assertEquals(error.getMessage(), Constants.REMOTE_SERVER_CLOSED_WHILE_READING_INBOUND_RESPONSE_BODY);
        }
    }

    private HttpCarbonMessage send(int port) throws InterruptedException {
        HttpCarbonMessage request = new HttpCarbonMessage(new DefaultHttpRequest(HttpVersion.HTTP_1_1,
                                                                                 HttpMethod.GET, "/truncated"));
        request.setProperty(Constants.HTTP_PORT, port);
        request.setProperty(Constants.PROTOCOL, Constants.HTTP_SCHEME);
        request.setProperty(Constants.HTTP_HOST, "localhost");
        request.setHttpMethod(Constants.HTTP_GET_METHOD);
        request.addHttpContent(new DefaultLastHttpContent());

        CountDownLatch headersReceived = new CountDownLatch(1);
        DefaultHttpConnectorListener listener = new DefaultHttpConnectorListener(headersReceived);
        clientConnector.send(request).setHttpConnectorListener(listener);
        assertTrue(headersReceived.await(10, TimeUnit.SECONDS), "No response received");
        HttpCarbonMessage response = listener.getHttpResponseMessage();
        assertNotNull(response);
        return response;
    }

    // Waits, without consuming anything, until every byte the backend sent is queued, and returns those buffers.
    private static List<ByteBuf> awaitQueuedBody(HttpCarbonMessage response) throws Exception {
        Object collector = response.getBlockingEntityCollector();
        Field field = collector.getClass().getDeclaredField("httpContentQueue");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        BlockingQueue<HttpContent> queue = (BlockingQueue<HttpContent>) field.get(collector);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            List<ByteBuf> buffers = new ArrayList<>();
            int queued = 0;
            for (HttpContent content : queue.toArray(new HttpContent[0])) {
                if (!(content instanceof LastHttpContent)) {
                    buffers.add(content.content());
                    queued += content.content().readableBytes();
                }
            }
            if (queued == SENT_LENGTH) {
                return buffers;
            }
            TimeUnit.MILLISECONDS.sleep(20);
        }
        throw new AssertionError("The body that was sent did not reach the queue");
    }

    @AfterClass
    public void cleanUp() throws InterruptedException {
        connectorFactory.shutdown();
    }

    /**
     * Declares a body of {@link #DECLARED_LENGTH} bytes, sends {@link #SENT_LENGTH} of them, and closes the connection
     * when the test calls {@link #cut()}.
     */
    private static final class TruncatingBackend implements AutoCloseable {

        private final ServerSocket serverSocket;
        private final CountDownLatch cut = new CountDownLatch(1);
        private final Thread worker;

        TruncatingBackend() throws Exception {
            serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            worker = new Thread(this::serve, "truncating-backend");
            worker.setDaemon(true);
            worker.start();
        }

        int port() {
            return serverSocket.getLocalPort();
        }

        void cut() {
            cut.countDown();
        }

        private void serve() {
            try (Socket socket = serverSocket.accept()) {
                readRequestHead(socket.getInputStream());
                OutputStream out = socket.getOutputStream();
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + DECLARED_LENGTH
                        + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                out.write(new byte[SENT_LENGTH]);
                out.flush();
                cut.await(20, TimeUnit.SECONDS);
            } catch (Exception e) {
                // The test reports what it observed on the client side.
            }
        }

        private static void readRequestHead(InputStream in) throws Exception {
            int matched = 0;
            byte[] end = {'\r', '\n', '\r', '\n'};
            int b;
            while (matched < end.length && (b = in.read()) != -1) {
                matched = b == end[matched] ? matched + 1 : (b == '\r' ? 1 : 0);
            }
        }

        @Override
        public void close() throws Exception {
            cut.countDown();
            serverSocket.close();
            worker.join(TimeUnit.SECONDS.toMillis(5));
        }
    }
}
