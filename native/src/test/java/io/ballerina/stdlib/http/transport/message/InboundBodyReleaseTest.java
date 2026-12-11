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

package io.ballerina.stdlib.http.transport.message;

import io.ballerina.stdlib.http.api.HttpConstants;
import io.ballerina.stdlib.http.transport.contractimpl.common.states.StateUtil;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.DecoderResult;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultHttpResponse;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import org.testng.annotations.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;
import static org.testng.Assert.fail;

/**
 * Tests that the pooled buffers of an inbound body are returned when the body fails and nobody will read it. The
 * transport only reports a whole-body failure; the whole-body consumer releases, except for a request held for its
 * full payload, which has no consumer.
 */
public class InboundBodyReleaseTest {

    private static final int CHUNK_SIZE = 8192;

    @Test
    public void testFailureLeavesReleaseToWholeBodyListener() {
        HttpCarbonMessage message = newInboundMessage();
        ByteBuf first = queueChunk(message);
        ByteBuf second = queueChunk(message);
        AtomicReference<Exception> reported = new AtomicReference<>();
        List<Integer> refCountsAtFailure = new ArrayList<>();
        message.getFullHttpCarbonMessage().addListener(new FullHttpMessageListener() {
            @Override
            public void onComplete(HttpCarbonMessage httpCarbonMessage) {
                fail("A failed body must not complete");
            }

            @Override
            public void onError(Exception error) {
                refCountsAtFailure.add(first.refCnt());
                refCountsAtFailure.add(second.refCnt());
                message.releaseQueuedContent(error);
                reported.set(error);
            }
        });

        StateUtil.handleIncompleteInboundMessage(message, "body cut");

        assertEquals(refCountsAtFailure, List.of(1, 1), "The transport only reports the failure");
        assertEquals(first.refCnt(), 0);
        assertEquals(second.refCnt(), 0);
        assertNotNull(reported.get());
        assertEquals(reported.get().getMessage(), "body cut");
    }

    @Test
    public void testFailureWithNonReleasingListenerKeepsBodyQueued() {
        HttpCarbonMessage message = newInboundMessage();
        ByteBuf chunk = queueChunk(message);
        AtomicReference<Exception> reported = new AtomicReference<>();
        message.getFullHttpCarbonMessage().addListener(failureRecorder(reported));

        StateUtil.handleIncompleteInboundMessage(message, "body cut");

        assertNotNull(reported.get());
        assertEquals(chunk.refCnt(), 1, "Releasing is left to the consumer");
        message.releaseQueuedContent(reported.get());
        assertEquals(chunk.refCnt(), 0);
    }

    @Test
    public void testFailureBeforeWholeBodyListenerReleasesBody() {
        HttpCarbonMessage message = newInboundMessage();
        ByteBuf chunk = queueChunk(message);
        StateUtil.handleIncompleteInboundMessage(message, "body cut");
        assertEquals(chunk.refCnt(), 1, "Nobody asked for the whole body yet, so it stays readable");

        AtomicReference<Exception> reported = new AtomicReference<>();
        message.getFullHttpCarbonMessage().addListener(releasingConsumer(message, reported));

        assertEquals(chunk.refCnt(), 0);
        assertNotNull(reported.get());
    }

    @Test
    public void testFailedBodyStaysReadableForStreamReader() {
        HttpCarbonMessage message = newInboundMessage();
        ByteBuf chunk = queueChunk(message);

        StateUtil.handleIncompleteInboundMessage(message, "body cut");

        assertEquals(chunk.refCnt(), 1);
        HttpContent read = message.getHttpContent();
        assertEquals(read.content(), chunk);
        read.release();
        HttpContent end = message.getHttpContent();
        assertTrue(end instanceof LastHttpContent);
        assertTrue(end.decoderResult().isFailure());
    }

    @Test
    public void testFailureReleasesRequestHeldForFullPayload() {
        HttpCarbonMessage message = newInboundMessage();
        message.setProperty(HttpConstants.WAIT_FOR_FULL_REQUEST, true);
        ByteBuf chunk = queueChunk(message);

        StateUtil.handleIncompleteInboundMessage(message, "client went away");

        assertEquals(chunk.refCnt(), 0);
    }

    @Test(timeOut = 10000)
    public void testReaderAfterFailedWholeBodyReadGetsFailure() {
        HttpCarbonMessage message = newInboundMessage();
        ByteBuf chunk = queueChunk(message);
        message.getFullHttpCarbonMessage().addListener(releasingConsumer(message, new AtomicReference<>()));
        StateUtil.handleIncompleteInboundMessage(message, "body cut");

        assertEquals(chunk.refCnt(), 0);
        HttpContent end = message.getHttpContent();
        assertTrue(end instanceof LastHttpContent);
        assertEquals(end.decoderResult().cause().getMessage(), "body cut");
    }

    @Test(timeOut = 10000)
    public void testFailureAfterBodyReadToEndIsReadable() {
        HttpCarbonMessage message = newInboundMessage();
        message.addHttpContent(new DefaultLastHttpContent(newChunk()));
        message.setLastHttpContentArrived();
        message.getHttpContent().release();

        message.releaseQueuedContent(new IllegalStateException("unexpected end of input"));

        HttpContent end = message.getHttpContent();
        assertNotNull(end, "A failure after the whole body was read must still reach a later reader");
        assertEquals(end.decoderResult().cause().getMessage(), "unexpected end of input");
    }

    @Test(timeOut = 10000)
    public void testIoErrorFailureEndsReleasedBodyWithFailure() {
        HttpCarbonMessage message = newInboundMessage();
        ByteBuf chunk = queueChunk(message);
        message.getFullHttpCarbonMessage().addListener(releasingConsumer(message, new AtomicReference<>()));
        // An I/O error makes addHttpContent queue an end marker that does not carry the failure.
        UncheckedIOException rejected = rejectAfterIoError(message);

        message.notifyContentFailure(rejected);

        assertEquals(chunk.refCnt(), 0);
        HttpContent end = message.getHttpContent();
        assertTrue(end instanceof LastHttpContent);
        assertTrue(end.decoderResult().isFailure(), "A later reader must get the failure, not an empty body");
    }

    @Test
    public void testIoErrorReleasesRequestHeldForFullPayload() {
        HttpCarbonMessage message = newInboundMessage();
        message.setProperty(HttpConstants.WAIT_FOR_FULL_REQUEST, true);
        ByteBuf chunk = queueChunk(message);
        UncheckedIOException rejected = rejectAfterIoError(message);

        message.notifyContentFailure(rejected);

        assertEquals(chunk.refCnt(), 0);
    }

    @Test
    public void testMalformedBodyReadAsWholeReleasesChunks() {
        HttpCarbonMessage message = newInboundMessage();
        ByteBuf first = queueChunk(message);
        ByteBuf second = queueChunk(message);
        LastHttpContent malformedEnd = new DefaultLastHttpContent();
        malformedEnd.setDecoderResult(DecoderResult.failure(new DecoderException("invalid chunk")));
        message.addHttpContent(malformedEnd);
        // The decoder's failed end is handled as the end of the body, so the whole-body read completes.
        message.setLastHttpContentArrived();

        AtomicReference<Exception> readError = new AtomicReference<>();
        message.getFullHttpCarbonMessage().addListener(new FullHttpMessageListener() {
            @Override
            public void onComplete(HttpCarbonMessage completed) {
                // Reads the body as ExternHttpDataSourceBuilder does.
                InputStream body = new HttpMessageDataStreamer(completed).getInputStream();
                try (body) {
                    while (body.read() != -1) {
                        // drain
                    }
                } catch (DecoderException | IOException e) {
                    readError.set(e);
                }
            }

            @Override
            public void onError(Exception error) {
                readError.set(error);
            }
        });

        assertEquals(readError.get().getMessage(), "invalid chunk");
        assertEquals(first.refCnt(), 0);
        assertEquals(second.refCnt(), 0);
    }

    private static HttpCarbonMessage newInboundMessage() {
        return new HttpCarbonMessage(new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK));
    }

    @Test(timeOut = 10000)
    public void testContentAfterFailedWholeBodyReadIsReleased() {
        HttpCarbonMessage message = newInboundMessage();
        ByteBuf chunk = queueChunk(message);
        message.getFullHttpCarbonMessage().addListener(releasingConsumer(message, new AtomicReference<>()));
        StateUtil.handleIncompleteInboundMessage(message, "client sent GOAWAY");

        // HTTP/2 keeps delivering DATA on a stream that a client GOAWAY failed.
        ByteBuf late = queueChunk(message);

        assertEquals(chunk.refCnt(), 0);
        assertEquals(late.refCnt(), 0, "Content that arrives after the failure has no reader");
        HttpContent end = message.getHttpContent();
        assertTrue(end instanceof LastHttpContent);
        assertTrue(end.decoderResult().isFailure());
    }

    @Test(timeOut = 10000)
    public void testContentAfterFailureIsReleasedForStreamReader() {
        HttpCarbonMessage message = newInboundMessage();
        ByteBuf chunk = queueChunk(message);
        StateUtil.handleIncompleteInboundMessage(message, "client sent GOAWAY");
        ByteBuf late = queueChunk(message);

        assertEquals(late.refCnt(), 0);
        HttpContent first = message.getHttpContent();
        assertEquals(first.content(), chunk, "What arrived before the failure stays readable");
        first.release();
        assertTrue(message.getHttpContent().decoderResult().isFailure());
    }

    @Test(timeOut = 10000)
    public void testContentBehindEndIsReleasedWhenEndIsRead() {
        BlockingEntityCollector collector = new BlockingEntityCollector(1000);
        ByteBuf body = newChunk();
        ByteBuf behind = newChunk();
        collector.addHttpContent(new DefaultHttpContent(body));
        collector.addHttpContent(new DefaultLastHttpContent());
        collector.addHttpContent(new DefaultHttpContent(behind));

        collector.getHttpContent().release();
        assertTrue(collector.getHttpContent() instanceof LastHttpContent);

        assertEquals(body.refCnt(), 0);
        assertEquals(behind.refCnt(), 0, "Content behind the end of the body was dropped without release");
    }

    @Test(timeOut = 10000)
    public void testContentBehindEndIsReleasedByWaitAndRelease() {
        BlockingEntityCollector collector = new BlockingEntityCollector(1000);
        ByteBuf body = newChunk();
        ByteBuf behind = newChunk();
        collector.addHttpContent(new DefaultHttpContent(body));
        collector.addHttpContent(new DefaultLastHttpContent());
        collector.addHttpContent(new DefaultHttpContent(behind));

        collector.waitAndReleaseAllEntities();

        assertEquals(body.refCnt(), 0);
        assertEquals(behind.refCnt(), 0, "Content behind the end of the body was dropped without release");
    }

    @Test(timeOut = 10000)
    public void testClosingStreamEarlyReleasesTheRest() throws IOException {
        CountingListener listener = new CountingListener();
        HttpCarbonMessage message = new HttpCarbonMessage(
                new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK), listener);
        ByteBuf first = queueChunk(message);
        ByteBuf second = queueChunk(message);
        ByteBuf third = queueChunk(message);

        InputStream body = new HttpMessageDataStreamer(message).getInputStream();
        byte[] buffer = new byte[CHUNK_SIZE];
        for (int read = 0; read < CHUNK_SIZE; ) {
            read += body.read(buffer, read, CHUNK_SIZE - read);
        }
        body.close();

        assertEquals(first.refCnt(), 0);
        assertEquals(second.refCnt(), 0, "A closed stream must release what it did not read");
        assertEquals(third.refCnt(), 0, "A closed stream must release what it did not read");
        assertEquals(listener.queuedBytes.get(), 0, "Dropped content must be reported so reading resumes");
    }

    @Test(timeOut = 10000)
    public void testContentAfterStreamCloseIsReleased() throws IOException {
        CountingListener listener = new CountingListener();
        HttpCarbonMessage message = new HttpCarbonMessage(
                new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK), listener);
        queueChunk(message);
        new HttpMessageDataStreamer(message).getInputStream().close();

        ByteBuf late = queueChunk(message);
        ByteBuf lastData = newChunk();
        message.addHttpContent(new DefaultLastHttpContent(lastData));
        message.waitAndReleaseAllEntities();

        assertEquals(late.refCnt(), 0, "Content arriving after the stream closed has no reader");
        assertEquals(lastData.refCnt(), 0);
        assertEquals(listener.queuedBytes.get(), 0, "Dropped content must be reported so reading resumes");
    }

    @Test(timeOut = 10000)
    public void testClosingStreamKeepsFailureMarker() throws IOException {
        HttpCarbonMessage message = newInboundMessage();
        queueChunk(message);
        message.releaseQueuedContent(new IllegalStateException("unexpected token"));

        new HttpMessageDataStreamer(message).getInputStream().close();

        HttpContent end = message.getHttpContent();
        assertTrue(end instanceof LastHttpContent);
        assertEquals(end.decoderResult().cause().getMessage(), "unexpected token");
    }

    @Test(timeOut = 10000)
    public void testDiscardUnreadBodyReleasesItAndMarksItReleased() {
        CountingListener listener = new CountingListener();
        HttpCarbonMessage message = new HttpCarbonMessage(
                new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK), listener);
        ByteBuf first = queueChunk(message);
        ByteBuf second = queueChunk(message);

        assertTrue(message.discardUnreadBody());

        assertEquals(first.refCnt(), 0);
        assertEquals(second.refCnt(), 0);
        assertEquals(listener.queuedBytes.get(), 0, "Dropped content must be reported so reading resumes");
        assertTrue(message.isContentReleased(), "A later read must report the content as released");
        ByteBuf late = newChunk();
        message.addHttpContent(new DefaultLastHttpContent(late));
        assertEquals(late.refCnt(), 0, "Content arriving after the discard has no reader");
        assertTrue(message.getHttpContent() instanceof LastHttpContent, "The end of the body stays observable");
    }

    @Test(timeOut = 10000)
    public void testDiscardUnreadBodyCancelsTheStreamOnce() {
        HttpCarbonMessage message = newInboundMessage();
        AtomicInteger cancels = new AtomicInteger();
        message.setStreamCanceller(cancels::incrementAndGet);
        queueChunk(message);

        assertTrue(message.discardUnreadBody());
        assertFalse(message.discardUnreadBody(), "A second discard must do nothing");

        assertEquals(cancels.get(), 1);
    }

    @Test(timeOut = 10000)
    public void testDiscardUnreadBodyLeavesForwardedBodyAlone() {
        HttpCarbonMessage message = newInboundMessage();
        AtomicInteger cancels = new AtomicInteger();
        message.setStreamCanceller(cancels::incrementAndGet);
        message.setPassthrough(true);
        List<HttpContent> forwarded = new ArrayList<>();
        message.getHttpContentAsync().setMessageListener(forwarded::add);
        ByteBuf chunk = queueChunk(message);

        assertFalse(message.discardUnreadBody(), "A body that is being forwarded must not be cut off");

        assertEquals(forwarded.size(), 1);
        assertEquals(chunk.refCnt(), 1, "The forwarded chunk belongs to the forwarder");
        assertFalse(message.isContentReleased());
        assertEquals(cancels.get(), 0);
        forwarded.forEach(HttpContent::release);
    }

    @Test(timeOut = 10000)
    public void testDiscardUnreadBodyAfterReleaseDoesNothing() {
        HttpCarbonMessage message = newInboundMessage();
        AtomicInteger cancels = new AtomicInteger();
        message.setStreamCanceller(cancels::incrementAndGet);
        message.addHttpContent(new DefaultLastHttpContent());
        message.waitAndReleaseAllEntities();

        assertFalse(message.discardUnreadBody());
        assertEquals(cancels.get(), 0);
    }

    @Test(timeOut = 10000)
    public void testClosingStreamEarlyCancelsTheStream() throws IOException {
        HttpCarbonMessage message = newInboundMessage();
        AtomicInteger cancels = new AtomicInteger();
        message.setStreamCanceller(cancels::incrementAndGet);
        queueChunk(message);
        queueChunk(message);

        new HttpMessageDataStreamer(message).getInputStream().close();

        assertEquals(cancels.get(), 1, "A stream closed early must stop the rest of the body");
    }

    private static UncheckedIOException rejectAfterIoError(HttpCarbonMessage message) {
        message.setIoException(new IOException("connection reset"));
        ByteBuf late = newChunk();
        UncheckedIOException rejected = expectThrows(UncheckedIOException.class,
                () -> message.addHttpContent(new DefaultHttpContent(late)));
        assertEquals(late.refCnt(), 0, "The rejected chunk is released by addHttpContent");
        return rejected;
    }

    private static ByteBuf queueChunk(HttpCarbonMessage message) {
        ByteBuf chunk = newChunk();
        message.addHttpContent(new DefaultHttpContent(chunk));
        return chunk;
    }

    private static ByteBuf newChunk() {
        ByteBuf chunk = PooledByteBufAllocator.DEFAULT.directBuffer(CHUNK_SIZE);
        chunk.writeZero(CHUNK_SIZE);
        return chunk;
    }

    // Releases on failure as ExternHttpDataSourceBuilder, the transport's whole-body consumer, does.
    private static FullHttpMessageListener releasingConsumer(HttpCarbonMessage message,
                                                             AtomicReference<Exception> reported) {
        return new FullHttpMessageListener() {
            @Override
            public void onComplete(HttpCarbonMessage httpCarbonMessage) {
                fail("A failed body must not complete");
            }

            @Override
            public void onError(Exception error) {
                message.releaseQueuedContent(error);
                reported.set(error);
            }
        };
    }

    private static FullHttpMessageListener failureRecorder(AtomicReference<Exception> reported) {
        return new FullHttpMessageListener() {
            @Override
            public void onComplete(HttpCarbonMessage httpCarbonMessage) {
                fail("A failed body must not complete");
            }

            @Override
            public void onError(Exception error) {
                reported.set(error);
            }
        };
    }
    private static final class CountingListener implements Listener {

        private final AtomicInteger queuedBytes = new AtomicInteger();

        @Override
        public void onAdd(HttpContent httpContent) {
            queuedBytes.addAndGet(httpContent.content().readableBytes());
        }

        @Override
        public void onRemove(HttpContent httpContent) {
            queuedBytes.addAndGet(-httpContent.content().readableBytes());
        }

        @Override
        public void resumeReadInterest() {
        }
    }
}
