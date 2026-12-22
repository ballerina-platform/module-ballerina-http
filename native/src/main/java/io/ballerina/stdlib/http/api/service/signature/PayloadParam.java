/*
 * Copyright (c) 2020, WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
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

package io.ballerina.stdlib.http.api.service.signature;

import io.ballerina.runtime.api.creators.ValueCreator;
import io.ballerina.runtime.api.types.ArrayType;
import io.ballerina.runtime.api.types.IntersectionType;
import io.ballerina.runtime.api.types.PredefinedTypes;
import io.ballerina.runtime.api.types.Type;
import io.ballerina.runtime.api.types.TypeTags;
import io.ballerina.runtime.api.types.UnionType;
import io.ballerina.runtime.api.utils.JsonUtils;
import io.ballerina.runtime.api.utils.StringUtils;
import io.ballerina.runtime.api.utils.TypeUtils;
import io.ballerina.runtime.api.utils.ValueUtils;
import io.ballerina.runtime.api.utils.XmlUtils;
import io.ballerina.runtime.api.values.BArray;
import io.ballerina.runtime.api.values.BError;
import io.ballerina.runtime.api.values.BObject;
import io.ballerina.runtime.api.values.BRefValue;
import io.ballerina.runtime.api.values.BString;
import io.ballerina.runtime.api.values.BXml;
import io.ballerina.stdlib.constraint.Constraints;
import io.ballerina.stdlib.http.api.HttpConstants;
import io.ballerina.stdlib.http.api.HttpUtil;
import io.ballerina.stdlib.http.api.service.signature.builder.AbstractPayloadBuilder;
import io.ballerina.stdlib.http.api.service.signature.builder.JsonPayloadBuilder;
import io.ballerina.stdlib.http.api.service.signature.builder.StringPayloadBuilder;
import io.ballerina.stdlib.http.api.service.signature.builder.XmlDataSourceBuilder;
import io.ballerina.stdlib.http.api.service.signature.converter.JsonToRecordConverter;
import io.ballerina.stdlib.http.api.service.signature.converter.XmlToRecordConverter;
import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.ballerina.stdlib.mime.util.EntityBodyHandler;
import io.ballerina.stdlib.mime.util.MimeConstants;

import java.io.ByteArrayInputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import static io.ballerina.stdlib.http.api.HttpErrorType.INTERNAL_PAYLOAD_BINDING_LISTENER_ERROR;
import static io.ballerina.stdlib.http.api.HttpErrorType.INTERNAL_PAYLOAD_VALIDATION_LISTENER_ERROR;
import static io.ballerina.stdlib.http.api.service.signature.builder.AbstractPayloadBuilder.getBuilder;
import static io.ballerina.stdlib.mime.util.MimeConstants.REQUEST_ENTITY_FIELD;

/**
 * {@code {@link PayloadParam }} represents a payload parameter details.
 *
 * @since slp8
 */
public class PayloadParam implements Parameter {

    private int index;
    private Type type;
    private final String token;
    private boolean readonly;
    private boolean nilable;
    private final List<String> mediaTypes = new ArrayList<>();
    private Type customParameterType;
    private final boolean requireConstraintValidation;
    private final boolean laxDataBinding;

    PayloadParam(String token, boolean constraintValidation, boolean laxDataBinding) {
        this.token = token;
        this.requireConstraintValidation = constraintValidation;
        this.laxDataBinding = laxDataBinding;
    }

    public void init(Type type, Type customParameterType, int index) {
        this.type = type;
        this.customParameterType = customParameterType;
        this.index = index;
        validatePayloadParam(type);
    }

    @Override
    public String getTypeName() {
        return HttpConstants.PAYLOAD_PARAM;
    }

    public int getIndex() {
        return this.index;
    }

    public Type getType() {
        return this.type;
    }

    public String getToken() {
        return this.token;
    }

    List<String> getMediaTypes() {
        return mediaTypes;
    }

    private void validatePayloadParam(Type parameterType) {
        if (parameterType instanceof IntersectionType) {
            // Assumes that the only intersection type is readonly
            List<Type> memberTypes = ((IntersectionType) parameterType).getConstituentTypes();
            int size = memberTypes.size();
            if (size > 2) {
                throw HttpUtil.createHttpError("invalid payload param type '" + parameterType.getName() +
                                "': only readonly intersection is allowed");
            }
            for (Type type : memberTypes) {
                if (type.getTag() == TypeTags.READONLY_TAG) {
                    this.readonly = true;
                    continue;
                }
                parameterType = type;
            }
        }

        if (parameterType instanceof UnionType) {
            List<Type> memberTypes = ((UnionType) parameterType).getMemberTypes();
            for (Type type : memberTypes) {
                if (type.getTag() == TypeTags.INTERSECTION_TAG) {
                    this.readonly = true;
                    continue;
                }
                if (type.getTag() == TypeTags.NULL_TAG) {
                    this.nilable = true;
                }
            }
        }
        this.type = parameterType;
    }

    public void populateFeed(BObject inRequest, HttpCarbonMessage httpCarbonMessage, Object[] paramFeed) {
        BObject inRequestEntity = (BObject) inRequest.get(REQUEST_ENTITY_FIELD);
        HttpUtil.populateEntityBody(inRequest, inRequestEntity, true, true);
        int index = this.getIndex();
        Type payloadType = this.getType();
        Object dataSource = EntityBodyHandler.getMessageDataSource(inRequestEntity);
        // Check if datasource is already available from interceptor service read
        // TODO : Validate the dataSource type with payload type and populate
        if (dataSource != null) {
            populateFeedWithAlreadyBuiltPayload(paramFeed, inRequestEntity, index, payloadType, dataSource,
                    HttpUtil.getContentTypeFromTransportMessage(httpCarbonMessage));
        } else {
            populateFeedWithFreshPayload(httpCarbonMessage, paramFeed, inRequestEntity, index, payloadType);
        }
    }

    /**
     * Gets the XML value of an already built payload of a request with an XML media type. A payload which is read as
     * text or binary is parsed to XML.
     */
    private static BXml getXmlDataSource(BObject inRequestEntity, String contentType, Object dataSource) {
        if (!AbstractPayloadBuilder.isXmlMediaType(contentType)) {
            return null;
        }
        if (dataSource instanceof BXml xml) {
            return xml;
        }
        if (dataSource instanceof BString text) {
            return XmlUtils.parse(text.getValue());
        }
        if (dataSource instanceof BArray bytes && bytes.getElementType().getTag() == TypeTags.BYTE_TAG) {
            // Decoded with the charset of the entity, as when the XML payload is read from the request
            return XmlDataSourceBuilder.construct(new ByteArrayInputStream(bytes.getBytes()), contentType,
                    inRequestEntity);
        }
        return null;
    }

    // The text of a payload that was read earlier as text, or as bytes, which are decoded with the charset of the
    // request
    private static BString getTextDataSource(Object dataSource, String contentType) {
        if (dataSource instanceof BString text) {
            return text;
        }
        if (dataSource instanceof BArray bytes && bytes.getElementType().getTag() == TypeTags.BYTE_TAG) {
            Charset charset = XmlDataSourceBuilder.getCharset(contentType);
            return StringUtils.fromString(new String(bytes.getBytes(), charset == null ? StandardCharsets.UTF_8 :
                    charset));
        }
        return null;
    }

    private void populateFeedWithAlreadyBuiltPayload(Object[] paramFeed, BObject inRequestEntity, int index,
                                                    Type payloadType, Object dataSource,
                                                    String contentType) {
        try {
            if (AbstractPayloadBuilder.isTextMediaType(contentType) && !StringPayloadBuilder.accepts(payloadType)) {
                // The same rules as for a payload that is read now: a text payload binds only to a text type
                throw HttpUtil.createHttpStatusCodeError(INTERNAL_PAYLOAD_BINDING_LISTENER_ERROR,
                        "incompatible type found: '" + payloadType + "'");
            }
            if (AbstractPayloadBuilder.isTextMediaType(contentType)) {
                BString text = getTextDataSource(dataSource, contentType);
                if (text != null) {
                    paramFeed[index] = validateConstraints(
                            new StringPayloadBuilder(payloadType).bindText(text, readonly));
                    return;
                }
            }
            if (XmlToRecordConverter.isBindableType(payloadType)) {
                BXml xmlDataSource = getXmlDataSource(inRequestEntity, contentType, dataSource);
                if (xmlDataSource != null) {
                    paramFeed[index] = validateConstraints(
                            XmlToRecordConverter.convert(payloadType, xmlDataSource, laxDataBinding, readonly));
                    return;
                }
            }
            // A payload that was read as JSON is already parsed, any other is raw text or bytes
            boolean parsedJson = Boolean.TRUE.equals(inRequestEntity.getNativeData(MimeConstants.PARSE_AS_JSON));
            if (!parsedJson && isJsonTarget(payloadType) &&
                    AbstractPayloadBuilder.isJsonOrUnknownMediaType(contentType) &&
                    (dataSource instanceof BString || isByteArray(dataSource))) {
                // As when the payload is read now, the text is parsed as JSON and then converted to the declared type
                dataSource = toJson(dataSource, false);
                parsedJson = true;
            } else if (isByteArray(dataSource) && isXmlType(payloadType)) {
                BXml xml = getXmlDataSource(inRequestEntity, contentType, dataSource);
                if (xml != null) {
                    dataSource = xml;
                }
            }
            switch (payloadType.getTag()) {
                case TypeTags.ARRAY_TAG:
                    paramFeed[index] = validateConstraints(convertAlreadyBuiltArrayPayload((ArrayType) payloadType,
                                                                                           dataSource, parsedJson));
                    break;
                case TypeTags.RECORD_TYPE_TAG:
                    dataSource = JsonToRecordConverter.convertJsonValue(payloadType, toJson(dataSource, parsedJson),
                            readonly, laxDataBinding);
                    paramFeed[index]  = validateConstraints(dataSource);
                    break;
                default:
                    paramFeed[index] = validateConstraints(convertAlreadyBuiltPayload(payloadType, dataSource,
                                                                                      parsedJson));
            }
        } catch (BError ex) {
            if (INTERNAL_PAYLOAD_VALIDATION_LISTENER_ERROR.getErrorName().equals(ex.getType().getName())) {
                throw ex;
            }
            String message = "data binding failed: " + HttpUtil.getPrintableErrorMsg(ex);
            throw HttpUtil.createHttpStatusCodeError(INTERNAL_PAYLOAD_BINDING_LISTENER_ERROR, message);
        }
    }

    private Object convertAlreadyBuiltArrayPayload(ArrayType payloadType, Object dataSource, boolean parsedJson) {
        int actualTypeTag = TypeUtils.getReferredType(payloadType.getElementType()).getTag();
        if (actualTypeTag == TypeTags.BYTE_TAG) {
            return convertToBytes(payloadType, dataSource);
        } else if (actualTypeTag == TypeTags.RECORD_TYPE_TAG) {
            return JsonToRecordConverter.convertJsonValue(payloadType, toJson(dataSource, parsedJson), readonly,
                    laxDataBinding);
        }
        return freezeIfReadonly(ValueUtils.convert(toJson(dataSource, parsedJson), payloadType), dataSource);
    }

    private static boolean isByteArray(Object dataSource) {
        return dataSource instanceof BArray bytes && bytes.getElementType().getTag() == TypeTags.BYTE_TAG;
    }

    // Whether a payload of the type is bound from JSON, as opposed to a text, xml or bytes type. A union is, when any
    // of its members is (`json` has the member `string` too).
    private static boolean isJsonTarget(Type payloadType) {
        Type type = AbstractPayloadBuilder.getNonNilableType(payloadType);
        if (type instanceof UnionType unionType) {
            return unionType.getMemberTypes().stream().anyMatch(PayloadParam::isJsonTarget);
        }
        return switch (type.getTag()) {
            case TypeTags.STRING_TAG, TypeTags.CHAR_STRING_TAG, TypeTags.FINITE_TYPE_TAG -> false;
            default -> !isXmlType(type) && !isByteArrayType(type);
        };
    }

    // The bytes of a payload that was read earlier as binary or text (UTF-8 encoded), converted to the declared type
    private Object convertToBytes(Type declaredType, Object dataSource) {
        Object bytesSource = dataSource instanceof BString text ?
                ValueCreator.createArrayValue(text.getValue().getBytes(StandardCharsets.UTF_8)) : dataSource;
        return freezeIfReadonly(ValueUtils.convert(bytesSource, declaredType), dataSource);
    }

    // A readonly parameter must not receive a mutable value. The cached payload itself is copied, not frozen.
    private Object freezeIfReadonly(Object value, Object cachedPayload) {
        if (readonly && value instanceof BRefValue refValue) {
            if (value == cachedPayload) {
                // The value that was read earlier stays mutable for its other users
                return refValue.frozenCopy(new HashMap<>());
            }
            refValue.freezeDirect();
        }
        return value;
    }

    // The value that was read earlier, as text, binary or JSON, is converted to the declared type, which fails with a
    // binding error when it cannot be.
    private Object convertAlreadyBuiltPayload(Type payloadType, Object dataSource, boolean parsedJson) {
        if (laxDataBinding && JsonPayloadBuilder.containsRecordType(payloadType)) {
            // Same relaxed conversion as for a payload that is read now, e.g. for `map<R>` and `R[]`. A union may
            // have a member other than the record, e.g. `R[]|string`, which is tried when this fails.
            try {
                return JsonToRecordConverter.convertJsonValue(payloadType, toJson(dataSource, parsedJson), readonly,
                        true);
            } catch (BError ignored) {
                // fall through to the conversion by the declared type
            }
        }
        if (dataSource instanceof BString text && isXmlType(payloadType)) {
            // A text is parsed as XML, not converted as a string, which would make an XML text node of any text
            // that does not start with `<`. A text that is not a well-formed document stays a text node.
            try {
                return freezeIfReadonly(ValueUtils.convert(XmlUtils.parse(text.getValue()), payloadType), dataSource);
            } catch (BError ignored) {
                return freezeIfReadonly(ValueUtils.convert(dataSource, payloadType), dataSource);
            }
        }
        if (dataSource instanceof BXml && isUnconstrainedXmlType(payloadType)) {
            // Already XML: converting it serializes and parses it again, which merges the nodes of a sequence that
            // starts and ends with a comment into one comment
            return readonly ? ((BXml) dataSource).frozenCopy(new HashMap<>()) : dataSource;
        }
        if (dataSource instanceof BString && isByteArrayType(payloadType)) {
            return convertToBytes(payloadType, dataSource);
        }
        return freezeIfReadonly(ValueUtils.convert(dataSource, payloadType), dataSource);
    }

    // `xml` (any sequence of nodes), not a narrower type such as `xml:Element`
    private static boolean isUnconstrainedXmlType(Type payloadType) {
        Type type = TypeUtils.getImpliedType(AbstractPayloadBuilder.getNonNilableType(payloadType));
        return type.getTag() == TypeTags.XML_TAG && PredefinedTypes.TYPE_XML.toString().equals(type.toString());
    }

    private static boolean isByteArrayType(Type payloadType) {
        return AbstractPayloadBuilder.getNonNilableType(payloadType) instanceof ArrayType arrayType &&
                TypeUtils.getReferredType(arrayType.getElementType()).getTag() == TypeTags.BYTE_TAG;
    }

    // The JSON value of a payload that was read earlier as JSON, text or binary. A payload that was read as JSON is
    // already parsed, and a JSON string in it must not be parsed again.
    private static Object toJson(Object dataSource, boolean parsedJson) {
        if (parsedJson) {
            return dataSource;
        }
        if (dataSource instanceof BString text) {
            return JsonUtils.parse(text.getValue());
        }
        if (dataSource instanceof BArray bytes && bytes.getElementType().getTag() == TypeTags.BYTE_TAG) {
            return JsonUtils.parse(new String(bytes.getBytes(), StandardCharsets.UTF_8));
        }
        return dataSource;
    }

    private static boolean isXmlType(Type payloadType) {
        return switch (AbstractPayloadBuilder.getNonNilableType(payloadType).getTag()) {
            case TypeTags.XML_TAG, TypeTags.XML_ELEMENT_TAG, TypeTags.XML_COMMENT_TAG, TypeTags.XML_PI_TAG,
                 TypeTags.XML_TEXT_TAG -> true;
            default -> false;
        };
    }

    private int populateFeedWithFreshPayload(HttpCarbonMessage inboundMessage, Object[] paramFeed,
                                             BObject inRequestEntity, int index, Type payloadType) {
        try {
            String contentType = HttpUtil.getContentTypeFromTransportMessage(inboundMessage);
            AbstractPayloadBuilder payloadBuilder = getBuilder(contentType, payloadType, laxDataBinding);
            Object payloadBuilderValue = payloadBuilder.getValue(inRequestEntity, this.readonly);
            paramFeed[index] = validateConstraints(payloadBuilderValue);
            inboundMessage.setProperty(HttpConstants.ENTITY_OBJ, inRequestEntity);
            return ++index;
        } catch (BError ex) {
            String typeName = ex.getType().getName();
            if (MimeConstants.NO_CONTENT_ERROR.equals(typeName) && this.nilable) {
                paramFeed[index] = null;
                return ++index;
            }
            if (INTERNAL_PAYLOAD_VALIDATION_LISTENER_ERROR.getErrorName().equals(typeName)) {
                throw ex;
            }
            String message = "data binding failed: " + HttpUtil.getPrintableErrorMsg(ex);
            throw HttpUtil.createHttpStatusCodeError(INTERNAL_PAYLOAD_BINDING_LISTENER_ERROR, message);
        }
    }

    private Object validateConstraints(Object payloadBuilderValue) {
        if (requireConstraintValidation) {
            Object result = Constraints.validate(payloadBuilderValue,
                                                 ValueCreator.createTypedescValue(this.customParameterType));
            if (result instanceof BError) {
                String message = "payload validation failed: " + HttpUtil.getPrintableErrorMsg((BError) result);
                throw HttpUtil.createHttpStatusCodeError(INTERNAL_PAYLOAD_VALIDATION_LISTENER_ERROR, message);
            }
        }
        return payloadBuilderValue;
    }
}
