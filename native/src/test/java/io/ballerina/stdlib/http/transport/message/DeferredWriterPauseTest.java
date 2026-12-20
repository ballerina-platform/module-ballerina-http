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

package io.ballerina.stdlib.http.transport.message;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.testng.SkipException;
import org.testng.annotations.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;

/**
 * Tests that a writer paused by a {@link DefaultBackPressureListener} waits outside the message monitor.
 */
public class DeferredWriterPauseTest {

    private static final String PINNED_EVENT = "jdk.VirtualThreadPinned";
    private static final long PAUSE_MILLIS = 300;
    private static final long PINNED_THRESHOLD_MILLIS = 100;

    @Test(description = "A writer paused on back pressure inside addHttpContent must not pin its carrier")
    public void testPausedWriterDoesNotPinTheCarrier() throws Exception {
        assertEquals(countPinnedEventsWhilePaused(false), 0);
    }

    @Test(description = "A pause taken inside a monitor pins, so the test above can detect pinning")
    public void testPauseInsideAMonitorPinsTheCarrier() throws Exception {
        if (Runtime.version().feature() >= 24) {
            throw new SkipException("JDK 24 and later no longer pin a virtual thread blocked in a monitor");
        }
        assertTrue(countPinnedEventsWhilePaused(true) > 0);
    }

    @Test(description = "While a writer is paused, other threads can still take the message monitor")
    public void testPausedWriterDoesNotHoldTheMessageMonitor() throws Exception {
        DefaultBackPressureListener backPressureListener = new DefaultBackPressureListener();
        Queue<HttpContent> written = new ConcurrentLinkedQueue<>();
        HttpCarbonMessage message = newPausingMessage(backPressureListener, written);

        Thread writer = Thread.ofVirtual().start(() -> message.addHttpContent(content("chunk")));
        waitUntilParked(writer);

        CompletableFuture<MessageFuture> monitorTaken =
                CompletableFuture.supplyAsync(message::getHttpContentAsync);
        assertTrue(monitorTaken.get(5, TimeUnit.SECONDS) != null, "The paused writer holds the message monitor");

        backPressureListener.onWritable();
        writer.join(Duration.ofSeconds(5));
        assertFalse(writer.isAlive(), "The writer was not resumed");
        assertEquals(written.size(), 1);
        written.forEach(HttpContent::release);
    }

    @Test(description = "A write that fails does not wait on a pause its listener recorded")
    public void testFailedWriteDoesNotPause() throws Exception {
        DefaultBackPressureListener backPressureListener = new DefaultBackPressureListener();
        Queue<HttpContent> written = new ConcurrentLinkedQueue<>();
        HttpCarbonMessage message = newPausingMessage(backPressureListener, written);
        message.setIoException(new IOException("stream reset"));

        CompletableFuture<Throwable> failure = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> failure.complete(
                expectThrows(RuntimeException.class, () -> message.addHttpContent(content("chunk")))));
        assertTrue(failure.get(5, TimeUnit.SECONDS).getCause() instanceof IOException);
        written.forEach(HttpContent::release);
    }

    @Test(description = "The writer of the last content does not wait, as nothing is written after it")
    public void testLastContentDoesNotPause() throws Exception {
        DefaultBackPressureListener backPressureListener = new DefaultBackPressureListener();
        Queue<HttpContent> written = new ConcurrentLinkedQueue<>();
        HttpCarbonMessage message = newPausingMessage(backPressureListener, written);

        Thread writer = Thread.ofVirtual().start(() -> message.addHttpContent(new DefaultLastHttpContent(
                Unpooled.copiedBuffer("end", StandardCharsets.UTF_8))));
        writer.join(Duration.ofSeconds(5));
        assertFalse(writer.isAlive(), "The writer of the last content is waiting for a resume that may never come");
        assertEquals(written.size(), 1);
        written.forEach(HttpContent::release);
    }

    @Test(description = "Setting a listener that delivers a whole queued body does not wait after its last content")
    public void testListenerTakingAWholeBodyDoesNotPause() throws Exception {
        DefaultBackPressureListener backPressureListener = new DefaultBackPressureListener();
        Queue<HttpContent> written = new ConcurrentLinkedQueue<>();
        HttpCarbonMessage message = new HttpCarbonRequest(
                new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/"));
        message.addHttpContent(content("chunk"));
        message.addHttpContent(new DefaultLastHttpContent());

        Thread writer = Thread.ofVirtual().start(() -> message.getHttpContentAsync().setMessageListener(
                httpContent -> {
                    written.add(httpContent);
                    backPressureListener.onUnWritable();
                }));
        writer.join(Duration.ofSeconds(5));
        assertFalse(writer.isAlive(), "Setting the listener waited after the body had ended");
        assertEquals(written.size(), 2);
        written.forEach(HttpContent::release);
    }

    @Test(description = "A nested write that ends its body drops its pause, so the enclosing write does not wait")
    public void testNestedLastContentDoesNotPauseTheEnclosingWrite() throws Exception {
        DefaultBackPressureListener innerListener = new DefaultBackPressureListener();
        Queue<HttpContent> written = new ConcurrentLinkedQueue<>();
        HttpCarbonMessage inner = newPausingMessage(innerListener, written);
        HttpCarbonMessage outer = newRelayingMessage(inner, new DefaultLastHttpContent(), written);

        Thread writer = Thread.ofVirtual().start(() -> outer.addHttpContent(content("chunk")));
        writer.join(Duration.ofSeconds(5));
        assertFalse(writer.isAlive(), "The enclosing write waited on the pause of a body that had ended");
        written.forEach(HttpContent::release);
    }

    @Test(description = "A nested write's pause is waited on once both message monitors have been released")
    public void testNestedPauseWaitsOutsideBothMonitors() throws Exception {
        DefaultBackPressureListener innerListener = new DefaultBackPressureListener();
        Queue<HttpContent> written = new ConcurrentLinkedQueue<>();
        HttpCarbonMessage inner = newPausingMessage(innerListener, written);
        HttpCarbonMessage outer = newRelayingMessage(inner, content("relayed"), written);

        Thread writer = Thread.ofVirtual().start(() -> outer.addHttpContent(content("chunk")));
        waitUntilParked(writer);
        assertTrue(CompletableFuture.supplyAsync(inner::getHttpContentAsync).get(5, TimeUnit.SECONDS) != null,
                   "The paused writer holds the inner message monitor");
        assertTrue(CompletableFuture.supplyAsync(outer::getHttpContentAsync).get(5, TimeUnit.SECONDS) != null,
                   "The paused writer holds the outer message monitor");

        innerListener.onWritable();
        writer.join(Duration.ofSeconds(5));
        assertFalse(writer.isAlive(), "The writer was not resumed");
        written.forEach(HttpContent::release);
    }

    @Test(description = "Content rejected after an I/O error is released, as the message owns it")
    public void testRejectedContentIsReleased() {
        HttpContent withListener = content("chunk");
        HttpCarbonMessage message = newPausingMessage(new DefaultBackPressureListener(), new ConcurrentLinkedQueue<>());
        message.setIoException(new IOException("stream reset"));
        expectThrows(RuntimeException.class, () -> message.addHttpContent(withListener));
        assertEquals(withListener.refCnt(), 0);

        HttpContent withoutListener = content("chunk");
        HttpCarbonMessage unread = new HttpCarbonRequest(
                new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/"));
        unread.setIoException(new IOException("stream reset"));
        expectThrows(RuntimeException.class, () -> unread.addHttpContent(withoutListener));
        assertEquals(withoutListener.refCnt(), 0);
    }

    @Test(description = "Outside a message, a paused listener still blocks the caller until it is resumed")
    public void testPauseOutsideAMessageBlocksTheCaller() throws Exception {
        DefaultBackPressureListener backPressureListener = new DefaultBackPressureListener();
        Thread writer = Thread.ofVirtual().start(backPressureListener::onUnWritable);
        waitUntilParked(writer);
        assertTrue(writer.isAlive(), "The caller did not block");

        backPressureListener.onWritable();
        writer.join(Duration.ofSeconds(5));
        assertFalse(writer.isAlive(), "The caller was not resumed");
    }

    private static long countPinnedEventsWhilePaused(boolean insideMonitor) throws Exception {
        Path recordingFile = Files.createTempFile("pinning", ".jfr");
        try (Recording recording = new Recording()) {
            recording.enable(PINNED_EVENT).withThreshold(Duration.ofMillis(PINNED_THRESHOLD_MILLIS))
                    .withStackTrace();
            recording.start();

            DefaultBackPressureListener backPressureListener = new DefaultBackPressureListener();
            Queue<HttpContent> written = new ConcurrentLinkedQueue<>();
            HttpCarbonMessage message = newPausingMessage(backPressureListener, written);
            Object monitor = new Object();
            Thread writer = Thread.ofVirtual().start(() -> {
                if (insideMonitor) {
                    synchronized (monitor) {
                        backPressureListener.onUnWritable();
                    }
                } else {
                    message.addHttpContent(content("chunk"));
                }
            });
            Thread.sleep(PAUSE_MILLIS);
            backPressureListener.onWritable();
            writer.join(Duration.ofSeconds(10));
            assertFalse(writer.isAlive(), "The writer was not resumed");
            written.forEach(HttpContent::release);

            recording.stop();
            recording.dump(recordingFile);
            List<RecordedEvent> events = RecordingFile.readAllEvents(recordingFile);
            return events.stream().filter(event -> event.getEventType().getName().equals(PINNED_EVENT)).count();
        } finally {
            Files.deleteIfExists(recordingFile);
        }
    }

    // Mirrors the outbound writers: every chunk is handed to the listener, which pauses on back pressure.
    private static HttpCarbonMessage newPausingMessage(DefaultBackPressureListener backPressureListener,
                                                       Queue<HttpContent> written) {
        HttpCarbonMessage message = new HttpCarbonRequest(
                new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/"));
        message.getHttpContentAsync().setMessageListener(httpContent -> {
            written.add(httpContent);
            backPressureListener.onUnWritable();
        });
        return message;
    }

    // A message whose listener writes the given content to another message for each chunk it is handed.
    private static HttpCarbonMessage newRelayingMessage(HttpCarbonMessage target, HttpContent relayed,
                                                        Queue<HttpContent> written) {
        HttpCarbonMessage message = new HttpCarbonRequest(
                new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/"));
        message.getHttpContentAsync().setMessageListener(httpContent -> {
            written.add(httpContent);
            target.addHttpContent(relayed);
        });
        return message;
    }

    private static HttpContent content(String data) {
        return new DefaultHttpContent(Unpooled.copiedBuffer(data, StandardCharsets.UTF_8));
    }

    private static void waitUntilParked(Thread thread) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (thread.getState() != Thread.State.WAITING && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(thread.getState(), Thread.State.WAITING, "The writer did not pause");
    }
}
