/*
 * Copyright (c) 2026, WSO2 LLC. (http://www.wso2.com).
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

package io.ballerina.stdlib.http.api.util;

import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.ballerina.stdlib.http.transport.message.HttpCarbonResponse;
import io.ballerina.stdlib.http.transport.message.HttpMessageDataStreamer;
import io.ballerina.stdlib.mime.util.EntityBodyChannel;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.DefaultHttpResponse;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.testng.SkipException;
import org.testng.annotations.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.ReadableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;

/**
 * Tests that a streamed body read through mime's {@link EntityBodyChannel}, as http wraps its network bodies, does
 * not pin the virtual thread's carrier.
 */
public class StreamedBodyReadPinningTest {

    private static final String PINNED_EVENT = "jdk.VirtualThreadPinned";
    private static final long CONTENT_DELAY_MILLIS = 200;
    private static final long PINNED_THRESHOLD_MILLIS = 50;

    @Test(description = "A virtual thread waiting for the next content of a streamed body, through the mime channel "
            + "that http wraps it in, must not pin its carrier")
    public void testWaitingForContentDoesNotPinTheCarrier() throws Exception {
        assertEquals(countPinnedEventsWhileWaitingForContent(EntityBodyChannel::new), 0);
    }

    @Test(description = "The JDK channel over the same stream pins, so the test above can detect pinning")
    public void testWaitingThroughTheJdkChannelPinsTheCarrier() throws Exception {
        if (Runtime.version().feature() >= 24) {
            throw new SkipException("JDK 24 and later no longer pin a virtual thread blocked in a monitor");
        }
        assertTrue(countPinnedEventsWhileWaitingForContent(Channels::newChannel) > 0);
    }

    private static long countPinnedEventsWhileWaitingForContent(
            Function<InputStream, ? extends ReadableByteChannel> channelFactory) throws Exception {
        Path recordingFile = Files.createTempFile("pinning", ".jfr");
        try (Recording recording = new Recording()) {
            recording.enable(PINNED_EVENT).withThreshold(Duration.ofMillis(PINNED_THRESHOLD_MILLIS))
                    .withStackTrace();
            recording.start();

            HttpCarbonMessage message = newMessage();
            ReadableByteChannel channel = channelFactory.apply(new HttpMessageDataStreamer(message).getInputStream());
            AtomicReference<Integer> bytesRead = new AtomicReference<>();
            Thread reader = Thread.ofVirtual().start(() -> {
                try {
                    bytesRead.set(channel.read(ByteBuffer.allocate(16)));
                } catch (IOException e) {
                    bytesRead.set(-2);
                }
            });
            waitUntilBlocked(reader);
            Thread.sleep(CONTENT_DELAY_MILLIS);
            message.addHttpContent(new DefaultLastHttpContent(Unpooled.copiedBuffer("data", StandardCharsets.UTF_8)));
            reader.join(Duration.ofSeconds(10));
            assertEquals(bytesRead.get(), Integer.valueOf(4), "The reader did not get the content");

            recording.stop();
            recording.dump(recordingFile);
            List<RecordedEvent> events = RecordingFile.readAllEvents(recordingFile);
            return events.stream().filter(event -> event.getEventType().getName().equals(PINNED_EVENT)).count();
        } finally {
            Files.deleteIfExists(recordingFile);
        }
    }

    private static void waitUntilBlocked(Thread reader) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (!isBlocked(reader) && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertTrue(isBlocked(reader), "The reader did not block waiting for content: " + reader.getState());
    }

    // The entity collector waits with a timeout, so a blocked reader is in either state.
    private static boolean isBlocked(Thread reader) {
        Thread.State state = reader.getState();
        return state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING;
    }

    private static HttpCarbonMessage newMessage() {
        return new HttpCarbonResponse(new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK));
    }
}
