/*
 *  Copyright (c) 2020, WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
 *
 *  WSO2 Inc. licenses this file to you under the Apache License,
 *  Version 2.0 (the "License"); you may not use this file except
 *  in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing,
 *  software distributed under the License is distributed on an
 *  "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 *  KIND, either express or implied.  See the License for the
 *  specific language governing permissions and limitations
 *  under the License.
 */

package io.ballerina.stdlib.http.api.nativeimpl;

import io.ballerina.runtime.api.Environment;
import io.ballerina.runtime.api.creators.ErrorCreator;
import io.ballerina.runtime.api.creators.ValueCreator;
import io.ballerina.runtime.api.utils.StringUtils;
import io.ballerina.runtime.api.values.BError;
import io.ballerina.runtime.api.values.BObject;
import io.ballerina.stdlib.http.api.HttpUtil;
import io.ballerina.stdlib.http.api.client.actions.CallControls;
import io.ballerina.stdlib.http.transport.message.FullHttpMessageListener;
import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.ballerina.stdlib.http.transport.message.HttpMessageDataStreamer;
import io.ballerina.stdlib.io.channels.base.Channel;
import io.ballerina.stdlib.io.utils.IOConstants;
import io.ballerina.stdlib.io.utils.IOUtils;
import io.ballerina.stdlib.mime.nativeimpl.MimeDataSourceBuilder;
import io.ballerina.stdlib.mime.nativeimpl.MimeEntityBody;
import io.ballerina.stdlib.mime.util.EntityBodyChannel;
import io.ballerina.stdlib.mime.util.EntityBodyHandler;
import io.ballerina.stdlib.mime.util.EntityWrapper;
import io.ballerina.stdlib.mime.util.MimeUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

import static io.ballerina.stdlib.http.api.nativeimpl.ExternUtils.getResult;
import static io.ballerina.stdlib.mime.util.EntityBodyHandler.constructBlobDataSource;
import static io.ballerina.stdlib.mime.util.EntityBodyHandler.constructJsonDataSource;
import static io.ballerina.stdlib.mime.util.EntityBodyHandler.constructStringDataSource;
import static io.ballerina.stdlib.mime.util.EntityBodyHandler.constructXmlDataSource;
import static io.ballerina.stdlib.mime.util.EntityBodyHandler.isStreamingRequired;
import static io.ballerina.stdlib.mime.util.MimeConstants.ENTITY_BYTE_CHANNEL;
import static io.ballerina.stdlib.mime.util.MimeConstants.MESSAGE_DATA_SOURCE;
import static io.ballerina.stdlib.mime.util.MimeConstants.NO_CONTENT_ERROR;
import static io.ballerina.stdlib.mime.util.MimeConstants.PARSER_ERROR;
import static io.ballerina.stdlib.mime.util.MimeConstants.TRANSPORT_MESSAGE;

/**
 * A wrapper class to handle http protocol related functionality before the data source build.
 *
 * @since slp3
 */
public class ExternHttpDataSourceBuilder extends MimeDataSourceBuilder {

    private static final Logger log = LoggerFactory.getLogger(ExternHttpDataSourceBuilder.class);
    private static final String BYTE_STREAM_READ_BUFFER = "byte_stream_read_buffer";

    public static Object getNonBlockingByteArray(Environment env, BObject entityObj) {
        Object transportMessage = entityObj.getNativeData(TRANSPORT_MESSAGE);
        if (isStreamingRequired(entityObj) || transportMessage == null) {
            return getByteArray(entityObj);
        }
        try {
            Object messageDataSource = EntityBodyHandler.getMessageDataSource(entityObj);
            if (messageDataSource != null) {
                return getAlreadyBuiltByteArray(entityObj, messageDataSource);
            }
        } catch (Exception exception) {
            return createError(exception, "blob");
        }
        // access payload in non-blocking manner
        return env.yieldAndRun(() -> {
            try {
                CompletableFuture<Object> balFuture = new CompletableFuture<>();
                constructNonBlockingDataSource(balFuture, entityObj, SourceType.BLOB);
                return getResult(balFuture);
            } catch (Exception exception) {
                return createError(exception, "blob");
            }
        });
    }

    public static Object getNonBlockingJson(Environment env, BObject entityObj) {
        if (isStreamingRequired(entityObj)) {
            return getJson(entityObj);
        }
        try {
            Object dataSource = EntityBodyHandler.getMessageDataSource(entityObj);
            if (dataSource != null) {
                return getAlreadyBuiltJson(dataSource);
            }
        } catch (Exception exception) {
            return createError(exception, "json");
        }
        // access payload in non-blocking manner
        return env.yieldAndRun(() -> {
            try {
                CompletableFuture<Object> balFuture = new CompletableFuture<>();
                constructNonBlockingDataSource(balFuture, entityObj, SourceType.JSON);
                return getResult(balFuture);
            } catch (Exception exception) {
                return createError(exception, "json");
            }
        });
    }

    public static Object getNonBlockingText(Environment env, BObject entityObj) {
        if (isStreamingRequired(entityObj)) {
            return getText(entityObj);
        }
        try {
            Object dataSource = EntityBodyHandler.getMessageDataSource(entityObj);
            if (dataSource != null) {
                return io.ballerina.runtime.api.utils.StringUtils.fromString(MimeUtil.getMessageAsString(dataSource));
            }
        } catch (Exception exception) {
            return createError(exception, "text");
        }
        // access payload in non-blocking manner
        return env.yieldAndRun(() -> {
            try {
                CompletableFuture<Object> balFuture = new CompletableFuture<>();
                constructNonBlockingDataSource(balFuture, entityObj, SourceType.TEXT);
                return getResult(balFuture);
            } catch (Exception exception) {
                return createError(exception, "text");
            }
        });
    }

    public static Object getNonBlockingXml(Environment env, BObject entityObj) {
        if (isStreamingRequired(entityObj)) {
            return getXml(entityObj);
        }
        try {
            Object dataSource = EntityBodyHandler.getMessageDataSource(entityObj);
            if (dataSource != null) {
                return getAlreadyBuiltXml(dataSource);
            }
        } catch (Exception exception) {
            return createError(exception, "text");
        }
        // access payload in non-blocking manner
        return env.yieldAndRun(() -> {
            try {
                CompletableFuture<Object> balFuture = new CompletableFuture<>();
                constructNonBlockingDataSource(balFuture, entityObj, SourceType.XML);
                return getResult(balFuture);
            } catch (Exception exception) {
                return createError(exception, "text");
            }
        });
    }

    public static Object getByteChannel(BObject entityObj) {
        populateInputStream(entityObj);
        return MimeEntityBody.getByteChannel(entityObj);
    }

    public static void populateInputStream(BObject entityObj) {
        Object dataSource = entityObj.getNativeData(MESSAGE_DATA_SOURCE);
        if (Objects.nonNull(dataSource)) {
            return;
        }
        HttpCarbonMessage httpCarbonMessage = (HttpCarbonMessage) entityObj.getNativeData(TRANSPORT_MESSAGE);
        if (Objects.nonNull(httpCarbonMessage)) {
            HttpMessageDataStreamer httpMessageDataStreamer = new HttpMessageDataStreamer(httpCarbonMessage);

            long contentLength = HttpUtil.extractContentLength(httpCarbonMessage);
            if (contentLength > 0) {
                entityObj.addNativeData(ENTITY_BYTE_CHANNEL, new EntityWrapper(
                        new EntityBodyChannel(httpMessageDataStreamer.getInputStream())));
            }
        }
    }

    /**
     * Reads the next part of an entity body for a byte stream. Unlike mime's byte stream, which keeps reading until
     * it has {@code arraySize} bytes, this returns as soon as some bytes are available, so a streamed body is handed
     * on as it arrives.
     *
     * @param env       the Ballerina environment
     * @param entityObj the entity whose body is read
     * @param arraySize the maximum number of bytes to return
     * @return the bytes read, nil at the end of the body, or an error
     */
    public static Object readByteStreamEntry(Environment env, BObject entityObj, long arraySize) {
        return env.yieldAndRun(() -> {
            Channel byteChannel = null;
            try {
                byteChannel = EntityBodyHandler.getByteChannel(entityObj);
                if (byteChannel == null) {
                    return null;
                }
                byte[] buffer = getReadBuffer(entityObj, (int) arraySize);
                int bytesRead = byteChannel.getInputStream().read(buffer, 0, buffer.length);
                if (bytesRead == -1) {
                    closeByteStreamEntry(entityObj, byteChannel);
                    return null;
                }
                if (bytesRead < buffer.length) {
                    return ValueCreator.createArrayValue(Arrays.copyOf(buffer, bytesRead));
                }
                // A full buffer is handed over as it is, so the next read allocates a new one.
                entityObj.addNativeData(BYTE_STREAM_READ_BUFFER, null);
                return ValueCreator.createArrayValue(buffer);
            } catch (Exception e) {
                // A failed body cannot be read further, and closing releases the content the stream still holds.
                if (byteChannel != null) {
                    closeByteStreamEntry(entityObj, byteChannel);
                }
                return createReadError(e, entityObj);
            }
        });
    }

    private static BError createReadError(Exception cause, BObject entityObj) {
        // A body that failed because its call was aborted, by its total time running out or by the caller, has that as
        // the cause, which the caller finds by its type. The error stays an io:Error, as the stream declares.
        BError abortError = CallControls.callAbortError(entityObj.getNativeData(TRANSPORT_MESSAGE));
        BError causeError = abortError != null ? abortError : ErrorCreator.createError(cause);
        // Built like IOUtils.createError, which has no variant that keeps a cause
        return ErrorCreator.createError(IOUtils.getIOPackage(), IOConstants.ErrorCode.GenericError.errorCode(),
                                        StringUtils.fromString("Error occurred while reading stream: "
                                                                       + cause.getMessage()),
                                        causeError, null);
    }

    // Reused across reads, as most reads of a streamed body return fewer bytes than the array size.
    private static byte[] getReadBuffer(BObject entityObj, int arraySize) {
        if (entityObj.getNativeData(BYTE_STREAM_READ_BUFFER) instanceof byte[] buffer && buffer.length == arraySize) {
            return buffer;
        }
        byte[] buffer = new byte[arraySize];
        entityObj.addNativeData(BYTE_STREAM_READ_BUFFER, buffer);
        return buffer;
    }

    public static Object closeByteStream(BObject entityObj) {
        entityObj.addNativeData(BYTE_STREAM_READ_BUFFER, null);
        return MimeEntityBody.closeInputByteStream(entityObj);
    }

    private static void closeByteStreamEntry(BObject entityObj, Channel byteChannel) {
        EntityBodyHandler.closeByteChannel(byteChannel);
        entityObj.addNativeData(ENTITY_BYTE_CHANNEL, null);
        entityObj.addNativeData(BYTE_STREAM_READ_BUFFER, null);
    }

    public static void constructNonBlockingDataSource(CompletableFuture<Object> balFuture, BObject entity,
                                                      SourceType sourceType) {
        HttpCarbonMessage inboundMessage = extractTransportMessageFromEntity(entity);
        if (inboundMessage.isContentReleased()) {
            createErrorAndNotify(balFuture, "Entity body content is already released");
            return;
        }
        inboundMessage.getFullHttpCarbonMessage().addListener(new FullHttpMessageListener() {
            @Override
            public void onComplete(HttpCarbonMessage inboundMessage) {
                Object dataSource = null;
                HttpMessageDataStreamer dataStreamer = new HttpMessageDataStreamer(inboundMessage);
                InputStream inputStream = dataStreamer.getInputStream();
                try {
                    switch (sourceType) {
                        case JSON:
                            dataSource = constructJsonDataSource(entity, inputStream);
                            updateJsonDataSourceAndNotify(balFuture, entity, dataSource);
                            return;
                        case TEXT:
                            dataSource = constructStringDataSource(entity, inputStream);
                            break;
                        case XML:
                            dataSource = constructXmlDataSource(entity, inputStream);
                            break;
                        case BLOB:
                            dataSource = constructBlobDataSource(inputStream);
                            break;
                    }
                    updateDataSourceAndNotify(balFuture, entity, dataSource);
                } catch (Exception e) {
                    notifyError(balFuture, e, sourceType.toString().toLowerCase(Locale.ENGLISH));
                } finally {
                    try {
                        inputStream.close();
                    } catch (IOException exception) {
                        log.error("Error occurred while closing the inbound data stream", exception);
                    }
                }
            }

            @Override
            public void onError(Exception ex) {
                createErrorAndNotify(balFuture, "Error occurred while extracting content from message : " +
                        ex.getMessage());
            }
        });
    }

    private static Object notifyError(Exception exception, String type) {
        return createError(exception, type);
    }

    private static Object notifyError(CompletableFuture<Object> balFuture, Exception exception, String type) {
        BError error = (BError) createError(exception, type);
        if (balFuture != null) {
            setReturnValuesAndNotify(balFuture, error);
            return null;
        }
        return error;
    }

    private static void createErrorAndNotify(CompletableFuture<Object> balFuture, String errMsg) {
        BError error = MimeUtil.createError(PARSER_ERROR, errMsg);
        setReturnValuesAndNotify(balFuture, error);
    }

    private static void setReturnValuesAndNotify(CompletableFuture<Object> balFuture, Object result) {
        balFuture.complete(result);
    }

    private static void updateDataSourceAndNotify(CompletableFuture<Object> balFuture, BObject entityObj,
                                                  Object result) {
        updateDataSource(entityObj, result);
        setReturnValuesAndNotify(balFuture, result);
    }

    private static void updateJsonDataSourceAndNotify(CompletableFuture<Object> balFuture, BObject entityObj,
                                                      Object result) {
        updateJsonDataSource(entityObj, result);
        setReturnValuesAndNotify(balFuture, result);
    }

    private static HttpCarbonMessage extractTransportMessageFromEntity(BObject entityObj) {
        HttpCarbonMessage message = (HttpCarbonMessage) entityObj.getNativeData(TRANSPORT_MESSAGE);
        if (message != null) {
            return message;
        }
        throw MimeUtil.createError(NO_CONTENT_ERROR, "Empty content");
    }

    /**
     * Type of content to construct the data source.
     */
    public enum SourceType {
        JSON,
        XML,
        TEXT,
        BLOB
    }

    private ExternHttpDataSourceBuilder() {}
}
