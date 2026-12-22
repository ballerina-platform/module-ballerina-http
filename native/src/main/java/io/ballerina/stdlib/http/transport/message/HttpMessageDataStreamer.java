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

import io.ballerina.stdlib.http.api.HttpUtil;
import io.ballerina.stdlib.http.transport.contract.Constants;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.DecoderResult;
import io.netty.handler.codec.EncoderException;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.LastHttpContent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

import static io.netty.util.internal.StringUtil.LINE_FEED;

/**
 * Provides input and output stream by taking the HttpCarbonMessage.
 */
public class HttpMessageDataStreamer {

    private static final Logger LOG = LoggerFactory.getLogger(HttpMessageDataStreamer.class);
    private static final int CONTENT_BUFFER_SIZE = 8192;

    private final HttpCarbonMessage httpCarbonMessage;
    private ByteBufAllocator pooledByteBufAllocator;
    private HttpMessageDataStreamer.ByteBufferInputStream byteBufferInputStream;
    private HttpMessageDataStreamer.ByteBufferOutputStream byteBufferOutputStream;

    public HttpMessageDataStreamer(HttpCarbonMessage httpCarbonMessage) {
        this.httpCarbonMessage = httpCarbonMessage;
    }

    public HttpMessageDataStreamer(HttpCarbonMessage httpCarbonMessage, ByteBufAllocator pooledByteBufAllocator) {
        this.httpCarbonMessage = httpCarbonMessage;
        this.pooledByteBufAllocator = pooledByteBufAllocator;
    }

    /**
     * A class which represents the InputStream of the ByteBuffers
     * No need to worry about thread safety of this class this is called only once by
     * for a message instance from one thread.
     */
    protected class ByteBufferInputStream extends InputStream {

        private boolean chunkFinished = true;
        private ByteBuffer byteBuffer;
        private HttpContent httpContent;
        private int referenceCount = 0;
        // A failed chunk met after some bytes were copied, thrown by the next read so those bytes are returned first
        private DecoderException pendingFailure;

        @Override
        public int read() {
            if (!awaitData()) {
                return -1;
            }
            int value = byteBuffer.get() & 0xff;
            releaseIfDrained();
            return value;
        }

        /**
         * Blocks only until some content is available, then returns what is already received, up to {@code len}
         * bytes, instead of waiting for {@code len} bytes. A streamed body is then delivered as it arrives.
         */
        @Override
        public int read(byte[] b, int off, int len) {
            Objects.checkFromIndexSize(off, len, b.length);
            if (len == 0) {
                return 0;
            }
            if (!awaitData()) {
                return -1;
            }
            int total = 0;
            while (true) {
                if (!chunkFinished) {
                    int bytesToCopy = Math.min(len - total, byteBuffer.remaining());
                    byteBuffer.get(b, off + total, bytesToCopy);
                    total += bytesToCopy;
                    releaseIfDrained();
                }
                if (total == len || httpContent instanceof LastHttpContent || httpCarbonMessage.isEmpty()) {
                    return total;
                }
                try {
                    loadNextChunk();
                } catch (DecoderException e) {
                    pendingFailure = e;
                    return total;
                }
            }
        }

        @Override
        public int available() {
            return chunkFinished ? 0 : byteBuffer.remaining();
        }

        /**
         * Blocks until a chunk with unread bytes is available, skipping empty ones.
         *
         * @return false once the body has ended
         */
        private boolean awaitData() {
            if (pendingFailure != null) {
                throw pendingFailure;
            }
            while (chunkFinished) {
                if (httpContent instanceof LastHttpContent) {
                    return false;
                }
                loadNextChunk();
            }
            return true;
        }

        private void loadNextChunk() {
            releaseHttpContent();
            httpContent = httpCarbonMessage.getHttpContent();
            if (httpContent != null) {
                referenceCount++;
            }
            validateHttpContent();
            byteBuffer = httpContent.content().nioBuffer();
            chunkFinished = !byteBuffer.hasRemaining();
        }

        private void releaseIfDrained() {
            if (!byteBuffer.hasRemaining()) {
                chunkFinished = true;
                byteBuffer = null;
                releaseHttpContent();
            }
        }

        private void validateHttpContent() {
            if (httpContent == null) {
                throw new DecoderException("No entity was added to the queue before the timeout");
            } else if (httpContent.decoderResult().isFailure()) {
                pendingFailure = new DecoderException(httpContent.decoderResult().cause().getMessage());
                throw pendingFailure;
            }
        }

        @Override
        public void close() throws IOException {
            chunkFinished = true;
            byteBuffer = null;
            releaseHttpContent();    //fix memory leak issue in error path
            if (!(httpContent instanceof LastHttpContent)) {
                // Closed before the end of the body: what is queued, or still to arrive, has no reader.
                httpCarbonMessage.discardBody();
            }
            super.close();
        }

        private void releaseHttpContent() {
            if (httpContent != null && referenceCount > 0) {
                httpContent.release();
                referenceCount--;
            }
        }
    }

    /**
     * A class which write byteStream into ByteBuffers and add those
     * ByteBuffers to Content Queue.
     * No need to worry about thread safety of this class this is called only once by
     * one thread at particular time.
     */
    public class ByteBufferOutputStream extends OutputStream {

        protected ByteBuf dataHolder;
        private boolean ended;

        @Override
        public void write(int b) {
            if (dataHolder == null) {
                dataHolder = getBuffer();
            }
            if (dataHolder.writableBytes() != 0) {
                dataHolder.writeByte((byte) b);
            } else {
                try {
                    httpCarbonMessage.addHttpContent(new DefaultHttpContent(dataHolder));
                    dataHolder = getBuffer();
                    dataHolder.writeByte((byte) b);
                } catch (RuntimeException ex) {
                    dataHolder = null;
                    throw new EncoderException(httpCarbonMessage.getIoException());
                }
            }
        }

        @Override
        public void flush() {
            // We don't have to support flush
        }

        @Override
        public void close() {
            if (ended) {
                return;
            }
            ended = true;
            try {
                if (dataHolder != null && dataHolder.isReadable()) {
                    httpCarbonMessage.addHttpContent(new DefaultLastHttpContent(dataHolder));
                } else {
                    httpCarbonMessage.addHttpContent(LastHttpContent.EMPTY_LAST_CONTENT);
                }
            } catch (RuntimeException ex) {
                throw new EncoderException(httpCarbonMessage.getIoException());
            } catch (Exception e) {
                LOG.error("Error while closing output stream but underlying resources are reset", e);
            } finally {
                byteBufferOutputStream = null;
            }
        }

        /**
         * Ends the body as failed, so the receiver sees it cut short instead of complete. The bytes not yet sent are
         * dropped. Does nothing if the body has already ended.
         *
         * @param cause why the body could not be completed
         * @return true if this ended the body, false if it had already ended or failed
         */
        public boolean abort(Throwable cause) {
            if (ended) {
                return false;
            }
            ended = true;
            if (dataHolder != null) {
                dataHolder.release();
                dataHolder = null;
            }
            LastHttpContent failedEnd = new DefaultLastHttpContent();
            failedEnd.setDecoderResult(DecoderResult.failure(cause));
            try {
                httpCarbonMessage.addHttpContent(failedEnd);
                return true;
            } catch (RuntimeException e) {
                // The message already failed with an I/O error, which ends it the same way
                LOG.debug("Outbound message already failed: {}", e.getMessage());
                return false;
            } finally {
                byteBufferOutputStream = null;
            }
        }
    }

    /**
     * A class which write event-stream into ByteBuffers and add those
     * ByteBuffers to Content Queue.
     * No need to worry about thread safety of this class this is called only once by
     * one thread at particular time.
     */
    protected class EventBufferOutputStream extends ByteBufferOutputStream {
        private int lastByte = 0;

        @Override
        public void write(int b) {
            // Buffer the data until a double line feed (indicating the end of an event)
            // or until CONTENT_BUFFER_SIZE is reached.
            if (this.dataHolder == null) {
                this.dataHolder = getBuffer();
            }
            if (hasDoubleLineFeed(b))  {
                try {
                    writeByte(b);
                    httpCarbonMessage.addHttpContent(new DefaultHttpContent(this.dataHolder));
                    this.dataHolder = null;
                } catch (RuntimeException ex) {
                    this.dataHolder = null;
                    throw new EncoderException(httpCarbonMessage.getIoException());
                }
            } else if (this.dataHolder.writableBytes() != 0) {
                writeByte(b);
            } else {
                try {
                    httpCarbonMessage.addHttpContent(new DefaultHttpContent(this.dataHolder));
                    this.dataHolder = getBuffer();
                    writeByte(b);
                } catch (RuntimeException ex) {
                    this.dataHolder = null;
                    throw new EncoderException(httpCarbonMessage.getIoException());
                }
            }
        }

        private void writeByte(int b) {
            this.dataHolder.writeByte((byte) b);
            this.lastByte = b;
        }

        private boolean hasDoubleLineFeed(int currentByte) {
            return currentByte == this.lastByte && this.lastByte == (int) LINE_FEED;
        }
    }

    private ByteBuf getBuffer() {
        if (pooledByteBufAllocator == null) {
            return Unpooled.buffer(CONTENT_BUFFER_SIZE);
        } else {
            return pooledByteBufAllocator.directBuffer(CONTENT_BUFFER_SIZE);
        }
    }

    public OutputStream getOutputStream() {
        if (HttpUtil.hasEventStreamContentType(httpCarbonMessage)) {
            return getEventBufferOutputStream();
        }
        return getByteBufferOutputStream();
    }

    private OutputStream getByteBufferOutputStream() {
        if (byteBufferOutputStream == null) {
            byteBufferOutputStream = new ByteBufferOutputStream();
        }
        return byteBufferOutputStream;
    }

    private OutputStream getEventBufferOutputStream() {
        if (byteBufferOutputStream == null) {
            byteBufferOutputStream = new EventBufferOutputStream();
        }
        return byteBufferOutputStream;
    }

    private InputStream createInputStreamIfNull() {
        if (byteBufferInputStream == null) {
            byteBufferInputStream = new HttpMessageDataStreamer.ByteBufferInputStream();
        }
        return byteBufferInputStream;
    }

    public InputStream getInputStream() {
        String contentEncodingHeader = httpCarbonMessage.getHeader(HttpHeaderNames.CONTENT_ENCODING.toString());
        if (contentEncodingHeader != null) {
            // removing the header because, we are handling the decoded content and we need to send out
            // as encoded one. so once this header is removed, transport will encode again by looking the
            // accept-encoding request header
            httpCarbonMessage.removeHeader(HttpHeaderNames.CONTENT_ENCODING.toString());
            try {
                InputStream source = createInputStreamIfNull();
                // Compressed bytes left in the source may not decode on their own, so a reader that keeps reading
                // while something is available would wait for the next chunk. Report nothing ready instead.
                if (contentEncodingHeader.equalsIgnoreCase(Constants.ENCODING_GZIP)) {
                    return new GZIPInputStream(source) {
                        @Override
                        public int available() {
                            return 0;
                        }
                    };
                } else if (contentEncodingHeader.equalsIgnoreCase(Constants.ENCODING_DEFLATE)) {
                    return new InflaterInputStream(source) {
                        @Override
                        public int available() {
                            return 0;
                        }
                    };
                } else if (!contentEncodingHeader.equalsIgnoreCase(Constants.HTTP_TRANSFER_ENCODING_IDENTITY)) {
                    LOG.warn("Unknown Content-Encoding: {}", contentEncodingHeader);
                }
            } catch (IOException e) {
                LOG.error("Error while creating inputStream for content-encoding: " + contentEncodingHeader, e);
            }
        }
        return createInputStreamIfNull();
    }
}
