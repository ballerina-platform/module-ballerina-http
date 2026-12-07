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
package io.ballerina.stdlib.http.transport.util;

import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.LastHttpContent;

import java.lang.reflect.Field;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Observes the content queued on a message without consuming anything from it, so that a test can wait for a
 * failure and for the release that follows it, and not for an elapsed time. Reading the queue through the message
 * would engage the body and change what the test is checking.
 */
public final class BodyQueueProbe {

    private BodyQueueProbe() {
    }

    /**
     * Waits until the body has failed, and its queued data has been released so that only the failure marker is
     * left.
     *
     * @param message   the message whose body failed
     * @param timeoutMs how long to wait at most
     * @return true if the data was released in time
     */
    public static boolean awaitFailedAndReleased(HttpCarbonMessage message, long timeoutMs) throws Exception {
        return await(message, timeoutMs, true);
    }

    /**
     * Waits until the body has failed, whatever has happened to its queued data.
     *
     * @param message   the message whose body failed
     * @param timeoutMs how long to wait at most
     * @return true if the failure was registered in time
     */
    public static boolean awaitFailed(HttpCarbonMessage message, long timeoutMs) throws Exception {
        return await(message, timeoutMs, false);
    }

    /**
     * Waits until some body data has reached the queue.
     *
     * @param message   the message that is receiving a body
     * @param timeoutMs how long to wait at most
     * @return true if data was queued in time
     */
    public static boolean awaitQueuedData(HttpCarbonMessage message, long timeoutMs) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        do {
            if (queued(message).length > 0 && hasData(queued(message))) {
                return true;
            }
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        return hasData(queued(message));
    }

    private static boolean hasData(HttpContent[] contents) {
        for (HttpContent content : contents) {
            if (!(content instanceof LastHttpContent)) {
                return true;
            }
        }
        return false;
    }

    private static HttpContent[] queued(HttpCarbonMessage message) throws Exception {
        Object collector = message.getBlockingEntityCollector();
        Field field = collector.getClass().getDeclaredField("httpContentQueue");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        BlockingQueue<HttpContent> queue = (BlockingQueue<HttpContent>) field.get(collector);
        return queue.toArray(new HttpContent[0]);
    }

    private static boolean await(HttpCarbonMessage message, long timeoutMs, boolean released) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        do {
            if (check(message, released)) {
                return true;
            }
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        return check(message, released);
    }

    private static boolean check(HttpCarbonMessage message, boolean released) throws Exception {
        Object collector = message.getBlockingEntityCollector();
        Field field = collector.getClass().getDeclaredField("httpContentQueue");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        BlockingQueue<HttpContent> queue = (BlockingQueue<HttpContent>) field.get(collector);
        boolean failed = false;
        boolean hasData = false;
        for (HttpContent content : queue.toArray(new HttpContent[0])) {
            if (content instanceof LastHttpContent) {
                failed |= content.decoderResult().isFailure();
            } else {
                hasData = true;
            }
        }
        return failed && (!released || !hasData);
    }
}
