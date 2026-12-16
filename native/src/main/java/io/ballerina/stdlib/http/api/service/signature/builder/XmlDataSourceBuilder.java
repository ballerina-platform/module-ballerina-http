/*
 * Copyright (c) 2022, WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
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
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package io.ballerina.stdlib.http.api.service.signature.builder;

import io.ballerina.runtime.api.creators.ErrorCreator;
import io.ballerina.runtime.api.utils.StringUtils;
import io.ballerina.runtime.api.utils.XmlUtils;
import io.ballerina.runtime.api.values.BObject;
import io.ballerina.runtime.api.values.BXml;
import io.ballerina.stdlib.io.channels.base.Channel;
import io.ballerina.stdlib.mime.util.EntityBodyHandler;
import io.ballerina.stdlib.mime.util.MimeConstants;
import io.ballerina.stdlib.mime.util.MimeUtil;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * Constructs the XML value of a request entity. The body is decoded with the {@code charset} parameter of the
 * media type of the request, which the XML parsing of the mime module does not apply to a body without an encoding
 * declaration. A body without a charset, or with UTF-8, is parsed as before.
 */
public final class XmlDataSourceBuilder {

    private XmlDataSourceBuilder() {
    }

    /**
     * Constructs the XML value from the byte channel of the entity.
     *
     * @param entity      the request entity
     * @param contentType the media type of the request, which gives the charset
     * @return the XML value
     */
    public static BXml construct(BObject entity, String contentType) {
        Channel byteChannel = EntityBodyHandler.getByteChannel(entity);
        if (byteChannel == null) {
            throw MimeUtil.createError(MimeConstants.NO_CONTENT_ERROR, "Empty xml payload");
        }
        try {
            return construct(byteChannel.getInputStream(), contentType, entity);
        } catch (IOException e) {
            throw ErrorCreator.createError(StringUtils.fromString(e.getMessage()));
        } finally {
            EntityBodyHandler.closeByteChannel(byteChannel);
        }
    }

    /**
     * Constructs the XML value from the bytes of the body.
     *
     * @param inputStream the bytes of the body
     * @param contentType the media type of the request, which gives the charset
     * @param entity      the request entity
     * @return the XML value
     */
    public static BXml construct(InputStream inputStream, String contentType, BObject entity) {
        Charset charset = getCharset(contentType);
        if (charset == null) {
            return EntityBodyHandler.constructXmlDataSource(entity, inputStream);
        }
        try {
            return XmlUtils.parse(new String(inputStream.readAllBytes(), charset));
        } catch (IOException e) {
            throw ErrorCreator.createError(StringUtils.fromString(e.getMessage()));
        }
    }

    /**
     * Gets the charset to decode a body with.
     *
     * @param contentType the media type of the request
     * @return the charset, or null when the default handling applies (no charset, UTF-8 or unsupported)
     */
    public static Charset getCharset(String contentType) {
        if (!MimeUtil.isNotNullAndEmpty(contentType)) {
            return null;
        }
        String charsetName = MimeUtil.getContentTypeParamValue(contentType, MimeConstants.CHARSET);
        if (!MimeUtil.isNotNullAndEmpty(charsetName)) {
            return null;
        }
        try {
            Charset charset = Charset.forName(charsetName.trim().replace("\"", ""));
            return StandardCharsets.UTF_8.equals(charset) ? null : charset;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
