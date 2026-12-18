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

import io.ballerina.runtime.api.types.ArrayType;
import io.ballerina.runtime.api.types.MapType;
import io.ballerina.runtime.api.types.Type;
import io.ballerina.runtime.api.types.TypeTags;
import io.ballerina.runtime.api.types.UnionType;
import io.ballerina.runtime.api.utils.TypeUtils;
import io.ballerina.runtime.api.utils.ValueUtils;
import io.ballerina.runtime.api.values.BError;
import io.ballerina.runtime.api.values.BObject;
import io.ballerina.runtime.api.values.BString;
import io.ballerina.stdlib.http.api.HttpErrorType;
import io.ballerina.stdlib.http.api.HttpUtil;
import io.ballerina.stdlib.http.api.service.signature.converter.StringToByteArrayConverter;
import io.ballerina.stdlib.http.api.service.signature.converter.UrlEncodedStringToMapConverter;
import io.ballerina.stdlib.mime.util.EntityBodyHandler;

import java.util.List;

/**
 * The string type payload builder.
 *
 * @since SwanLake update 1
 */
public class StringPayloadBuilder extends AbstractPayloadBuilder {
    private final Type payloadType;

    public StringPayloadBuilder(Type payloadType) {
        this.payloadType = payloadType;
    }

    @Override
    public Object getValue(BObject entity, boolean readonly) {
        BString dataSource = EntityBodyHandler.constructStringDataSource(entity);
        EntityBodyHandler.addMessageDataSource(entity, dataSource);
        return createValue(payloadType, readonly, dataSource);
    }

    /**
     * Whether a payload of a text media type can be bound to the type, with the rules of {@link #getValue}. It is
     * used for a payload that was read before the binding, so that it is bound with the same rules.
     *
     * @param declaredType the declared type of the payload parameter
     * @return true if the type can be bound from text
     */
    public static boolean accepts(Type declaredType) {
        Type effectiveType = TypeUtils.getImpliedType(declaredType);
        return switch (effectiveType.getTag()) {
            case TypeTags.STRING_TAG, TypeTags.CHAR_STRING_TAG, TypeTags.FINITE_TYPE_TAG,
                 TypeTags.MAP_TAG -> true;
            case TypeTags.ARRAY_TAG -> TypeUtils.getImpliedType(((ArrayType) effectiveType).getElementType())
                    .getTag() == TypeTags.BYTE_TAG;
            case TypeTags.UNION_TAG -> ((UnionType) effectiveType).getMemberTypes().stream()
                    .anyMatch(StringPayloadBuilder::accepts);
            default -> false;
        };
    }

    /**
     * Binds a text that was read before the binding with the rules of {@link #getValue}.
     *
     * @param dataSource the text
     * @param readonly   whether the parameter is readonly
     * @return the value of the declared type
     */
    public Object bindText(BString dataSource, boolean readonly) {
        return createValue(payloadType, readonly, dataSource);
    }

    private Object createValue(Type declaredType, boolean readonly, BString dataSource) {
        Type effectiveType = TypeUtils.getImpliedType(declaredType);
        if (effectiveType.getTag() == TypeTags.STRING_TAG) {
            return dataSource;
        } else if (effectiveType.getTag() == TypeTags.CHAR_STRING_TAG ||
                effectiveType.getTag() == TypeTags.FINITE_TYPE_TAG) {
            // A subtype of string, so the value is checked against it, which fails with a binding error
            return ValueUtils.convert(dataSource, effectiveType);
        } else if (effectiveType.getTag() == TypeTags.ARRAY_TAG) {
            return StringToByteArrayConverter.convert((ArrayType) effectiveType, dataSource, readonly);
        } else if (effectiveType.getTag() == TypeTags.MAP_TAG) {
            return UrlEncodedStringToMapConverter.convert((MapType) effectiveType, dataSource, readonly);
        } else if (effectiveType.getTag() == TypeTags.UNION_TAG) {
            List<Type> memberTypes = ((UnionType) effectiveType).getMemberTypes();
            for (Type memberType : memberTypes) {
                try {
                    return createValue(memberType, readonly, dataSource);
                } catch (BError ignored) {
                    // thrown errors are ignored until all the types are iterated
                }
            }
        }
        String message = "incompatible type found: '" + payloadType.toString() + "'";
        throw HttpUtil.createHttpStatusCodeError(HttpErrorType.INTERNAL_PAYLOAD_BINDING_LISTENER_ERROR, message);
    }
}
