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
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.util.ReferenceCountUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import static java.util.concurrent.TimeUnit.MILLISECONDS;

/**
 * Blocking entity collector.
 */
public class BlockingEntityCollector implements EntityCollector {

    private static final Logger LOG = LoggerFactory.getLogger(BlockingEntityCollector.class);

    private int soTimeOut;
    private EntityBodyState state;

    private BlockingQueue<HttpContent> httpContentQueue;
    private Lock readWriteLock;
    private Condition readCondition;
    private volatile boolean engaged;
    private volatile java.util.concurrent.Future<?> pendingRelease;

    BlockingEntityCollector(int soTimeOut) {
        this.soTimeOut = soTimeOut;
        this.state = EntityBodyState.EXPECTING;
        this.readWriteLock = new ReentrantLock();
        this.httpContentQueue = new LinkedBlockingQueue<>();
        this.readCondition = readWriteLock.newCondition();
    }

    public void addHttpContent(HttpContent httpContent) {
        try {
            readWriteLock.lock();
            state = EntityBodyState.CONSUMABLE;
            httpContentQueue.add(httpContent);
            readCondition.signalAll();
        } catch (Exception e) {
            LOG.error("Cannot put content to queue", e);
        } finally {
            readWriteLock.unlock();
        }
    }

    public void addMessageBody(ByteBuffer msgBody) {
        addHttpContent(new DefaultHttpContent(Unpooled.copiedBuffer(msgBody)));
    }

    public HttpContent getHttpContent() {
        engage();
        try {
            readWriteLock.lock();
            if (state == EntityBodyState.CONSUMABLE || state == EntityBodyState.EXPECTING) {
                waitForEntity();
                HttpContent httpContent = httpContentQueue.poll(soTimeOut, MILLISECONDS);

                if (httpContent instanceof LastHttpContent) {
                    state = EntityBodyState.CONSUMED;
                    httpContentQueue.clear();
                }

                return httpContent;
            }
        } catch (InterruptedException e) {
            LOG.error("Error while retrieving http content from queue", e);
        } finally {
            readWriteLock.unlock();
        }
        return null;
    }

    public ByteBuf getMessageBody() {
        HttpContent httpContent = getHttpContent();
        if (httpContent != null) {
            return httpContent.content();
        }
        return null;
    }

    public long getFullMessageLength() {
        engage();
        long size = 0;
        try {
            readWriteLock.lock();
            List<HttpContent> contentList = new ArrayList<>();
            while (state == EntityBodyState.CONSUMABLE || state == EntityBodyState.EXPECTING) {
                waitForEntity();
                HttpContent httpContent = httpContentQueue.poll(soTimeOut, MILLISECONDS);
                size += httpContent.content().readableBytes();
                contentList.add(httpContent);
                if (httpContent instanceof LastHttpContent || httpContent.decoderResult().isFailure()) {
                    // A failed decode never delivers a further LastHttpContent, so treat it as terminal too,
                    // instead of waiting out the full soTimeOut for content that will not arrive.
                    state = EntityBodyState.CONSUMED;
                }
            }
            httpContentQueue.addAll(contentList);
            state = EntityBodyState.CONSUMABLE;
        } catch (InterruptedException e) {
            LOG.warn("Error while getting full message length", e);
        } catch (Exception e) {
            LOG.error("Error while retrieving http content length", e);
        } finally {
            readWriteLock.unlock();
        }

        return size;
    }

    public long countMessageLengthTill(long maxSize) throws IllegalStateException {
        engage();
        long size = 0;
        try {
            readWriteLock.lock();
            List<HttpContent> contentList = new ArrayList<>();
            while (state == EntityBodyState.CONSUMABLE || state == EntityBodyState.EXPECTING) {
                waitForEntity();
                HttpContent httpContent = httpContentQueue.poll(soTimeOut, MILLISECONDS);
                if (httpContent == null) {
                    throw new IllegalStateException("poll timeout expired");
                }
                size += httpContent.content().readableBytes();
                if (httpContent.decoderResult().isFailure()) {
                    // A failed body must not look empty, so the read that follows raises the failure instead.
                    size = Math.max(size, maxSize);
                }
                contentList.add(httpContent);
                if (size >= maxSize) {
                    while (!httpContentQueue.isEmpty()) {
                        contentList.add(httpContentQueue.poll(soTimeOut, MILLISECONDS));
                    }
                    break;
                } else if ((httpContent instanceof LastHttpContent)) {
                    state = EntityBodyState.CONSUMED;
                }
            }
            httpContentQueue.addAll(contentList);
            state = EntityBodyState.CONSUMABLE;
        } catch (InterruptedException e) {
            LOG.warn("Error while getting full message length", e);
        } catch (IllegalStateException e) {
            LOG.warn("Error while retrieving http content", e);
            throw e;
        } catch (Exception e) {
            LOG.error("Error while retrieving http content length", e);
        } finally {
            readWriteLock.unlock();
        }

        return size;
    }

    private void waitForEntity() throws InterruptedException {
        while (httpContentQueue.isEmpty()) {
            if (!readCondition.await(soTimeOut, MILLISECONDS)) {
                break;
            }
        }
    }

    public void waitAndReleaseAllEntities() {
        engage();
        try {
            readWriteLock.lock();
            if (state == EntityBodyState.CONSUMABLE) {
                boolean isEndOfMessageProcessed = false;
                while (!isEndOfMessageProcessed) {
                    waitForEntity();
                    HttpContent httpContent = httpContentQueue.poll(soTimeOut, MILLISECONDS);
                    if (httpContent == null) {
                        LOG.warn("Timed out waiting for the end of the message body before releasing it");
                        break;
                    }
                    if (httpContent instanceof LastHttpContent) {
                        isEndOfMessageProcessed = true;
                        state = EntityBodyState.CONSUMED;
                        httpContentQueue.clear();
                    }
                    httpContent.release();
                }
            }
            state = EntityBodyState.EXPECTING;
        } catch (InterruptedException e) {
            LOG.error("Error while getting content from queue", e);
        } catch (Exception e) {
            LOG.error("Error while waiting and releasing the content", e);
        } finally {
            readWriteLock.unlock();
        }
    }

    private void engage() {
        engaged = true;
        java.util.concurrent.Future<?> release = pendingRelease;
        if (release != null) {
            release.cancel(false);
            pendingRelease = null;
        }
    }

    public boolean isEngaged() {
        return engaged;
    }

    public void setPendingRelease(java.util.concurrent.Future<?> pendingRelease) {
        this.pendingRelease = pendingRelease;
        if (engaged) {
            // A reader got in between scheduling and registering.
            pendingRelease.cancel(false);
            this.pendingRelease = null;
        }
    }

    public boolean tryReleaseQueuedEntities() {
        if (!readWriteLock.tryLock()) {
            return false;
        }
        try {
            if (!engaged) {
                releaseLocked();
            }
            return true;
        } finally {
            readWriteLock.unlock();
        }
    }

    public void releaseQueuedEntities() {
        try {
            readWriteLock.lock();
            releaseLocked();
        } finally {
            readWriteLock.unlock();
        }
    }

    private void releaseLocked() {
        // The last content carries no data, and a failed one is the marker that tells a later reader why the
        // body stopped, so it is kept.
        List<HttpContent> kept = new ArrayList<>();
        HttpContent httpContent;
        while ((httpContent = httpContentQueue.poll()) != null) {
            if (httpContent instanceof LastHttpContent) {
                kept.add(httpContent);
            } else {
                ReferenceCountUtil.safeRelease(httpContent);
            }
        }
        httpContentQueue.addAll(kept);
    }

    public boolean isEmpty() {
        try {
            readWriteLock.lock();
            return this.httpContentQueue.isEmpty();
        } finally {
            readWriteLock.unlock();
        }
    }

    public void completeMessage() {
        try {
            readWriteLock.lock();
            if (state == EntityBodyState.EXPECTING) {
                this.addHttpContent(new DefaultLastHttpContent());
            }
        } finally {
            readWriteLock.unlock();
        }
    }
}
