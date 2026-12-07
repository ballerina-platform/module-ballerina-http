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

import io.ballerina.stdlib.http.transport.contractimpl.common.states.StateUtil;
import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

/**
 * Tests that the delayed release of a failed body does not block on a busy collector, tries again once it is free,
 * and leaves a body alone once a reader has started on it.
 */
public class FailedBodyReleaseRetryTestCase {

    @AfterMethod(alwaysRun = true)
    public void reset() {
        StateUtil.setFailedBodyReleaseDelay(StateUtil.DEFAULT_FAILED_BODY_RELEASE_DELAY);
    }

    @Test(description = "A release due while the collector is busy is retried and happens once it is free")
    public void testBusyCollectorIsRetried() throws Exception {
        // Long enough that the holder has the lock well before the release falls due
        StateUtil.setFailedBodyReleaseDelay(3);
        HttpCarbonMessage message = newMessage();
        ByteBuf chunk = Unpooled.buffer(16).writeBytes(new byte[16]);
        message.addHttpContent(new DefaultHttpContent(chunk));
        // Registering the failure schedules the release 3 s later.
        StateUtil.handleIncompleteInboundMessage(message, "failed");

        Lock lock = collectorLock(message);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch free = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            lock.lock();
            locked.countDown();
            try {
                free.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                lock.unlock();
            }
        });
        try {
            holder.start();
            assertTrue(locked.await(5, TimeUnit.SECONDS));
            // The release is due while the collector is busy, and must wait.
            Thread.sleep(4000);
            assertEquals(chunk.refCnt(), 1, "The release must wait while the collector is busy");
        } finally {
            free.countDown();
            holder.join();
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (chunk.refCnt() > 0 && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertEquals(chunk.refCnt(), 0, "The retry should have released the chunk once the collector was free");
    }

    @Test(description = "A body a reader has started on is not released by the delayed release")
    public void testEngagedBodyIsNotReleased() throws Exception {
        StateUtil.setFailedBodyReleaseDelay(0.2);
        HttpCarbonMessage message = newMessage();
        ByteBuf first = Unpooled.buffer(16).writeBytes(new byte[16]);
        ByteBuf second = Unpooled.buffer(16).writeBytes(new byte[16]);
        message.addHttpContent(new DefaultHttpContent(first));
        message.addHttpContent(new DefaultHttpContent(second));
        StateUtil.handleIncompleteInboundMessage(message, "failed");

        // The reader takes the first chunk before the release is due, which engages the body.
        assertEquals(message.getHttpContent().content(), first);
        Thread.sleep(800);

        assertTrue(message.isBodyEngaged());
        assertEquals(second.refCnt(), 1, "A body being read must keep its data");
        assertFalse(message.isContentReleased());
        first.release();
        second.release();
    }

    @Test(description = "A negative delay that underflowed to -0.0 still keeps the data, and does not release at once")
    public void testNegativeZeroDoesNotRelease() throws Exception {
        StateUtil.setFailedBodyReleaseDelay(-0.0);
        HttpCarbonMessage message = newMessage();
        ByteBuf chunk = Unpooled.buffer(16).writeBytes(new byte[16]);
        message.addHttpContent(new DefaultHttpContent(chunk));
        StateUtil.handleIncompleteInboundMessage(message, "failed");
        Thread.sleep(300);
        assertEquals(chunk.refCnt(), 1, "A negative delay must never release");
        chunk.release();
    }

    private static HttpCarbonMessage newMessage() {
        return new HttpCarbonMessage(new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/"));
    }

    private static Lock collectorLock(HttpCarbonMessage message) throws Exception {
        Object collector = message.getBlockingEntityCollector();
        Field field = collector.getClass().getDeclaredField("readWriteLock");
        field.setAccessible(true);
        return (Lock) field.get(collector);
    }
}
