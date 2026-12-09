/*
 * Copyright (c) 2017, WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
 *
 * WSO2 Inc. licenses this file to you under the Apache License,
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

import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.http.HttpContent;

import java.nio.ByteBuffer;
import java.util.function.Consumer;

/**
 * Collects entity of the request/response.
 */
public interface EntityCollector {

    /**
     * Add httpContent to the queue.
     * @param httpContent httpContent
     */
    void addHttpContent(HttpContent httpContent);

    /**
     * Get the first httpContent from the queue.
     * @return HttpContent
     */
    HttpContent getHttpContent();

    /**
     * Get the first ByteBuffer version of the HttpContent from the queue.
     * @return ByteBuffer
     */
    ByteBuf getMessageBody();

    /**
     * Add the ByteBuffer version the httpContent to the queue.
     * @param msgBody ByteBuffer version of the httpContent.
     */
    void addMessageBody(ByteBuffer msgBody);

    /**
     * Check if the queue is empty.
     * @return true or false
     */
    boolean isEmpty();

    /**
     * Get the full message length.
     * @return message length
     */
    long getFullMessageLength();

    /**
     * Count the message length till the given message length and returns.
     * If the message length is shorter than the given length it returns with the
     * available message size. This method is blocking function. Hence, use with care.
     *
     * @param maxLength is the maximum length to count
     * @return counted length
     * @throws IllegalStateException if illegal state occurs in the absence of content
     */
    long countMessageLengthTill(long maxLength) throws IllegalStateException;

    /**
     * Complete the message.
     */
    void completeMessage();

    /**
     * This is need to release content before GC.
     */
    void waitAndReleaseAllEntities();

    /**
     * Release the content queued so far without waiting for more, for a body that failed part-way. The queue is left
     * with a single end marker that carries the failure, so a later reader gets the error instead of waiting.
     *
     * @param failure why the body failed
     */
    void releaseQueuedContent(Throwable failure);

    /**
     * Release the queued content of a body whose reader stopped before its end, handing each released content to
     * {@code onDrop} first. An end marker stays queued, so the end of the body can still be observed.
     *
     * @param onDrop told about each content before it is released
     */
    void dropQueuedContent(Consumer<HttpContent> onDrop);
}
