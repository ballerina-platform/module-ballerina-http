/*
 * Copyright (c) 2026, WSO2 LLC. (http://www.wso2.com) All Rights Reserved.
 *
 * WSO2 LLC. licenses this file to you under the Apache License,
 * Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License.
 * You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package io.ballerina.stdlib.http.api.service.signature;

import io.ballerina.runtime.api.creators.TypeCreator;
import io.ballerina.runtime.api.types.PredefinedTypes;
import io.ballerina.runtime.api.types.Type;
import io.ballerina.stdlib.http.api.service.signature.builder.AbstractPayloadBuilder;
import io.ballerina.stdlib.http.api.service.signature.builder.JsonPayloadBuilder;
import io.ballerina.stdlib.http.api.service.signature.builder.StringPayloadBuilder;
import io.ballerina.stdlib.http.api.service.signature.builder.XmlDataSourceBuilder;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

/**
 * Tests for the helpers that choose how a payload is bound: the media type, the charset and the declared type.
 */
public class PayloadTypeHelpersTest {

    @DataProvider(name = "textMediaTypes")
    public Object[][] textMediaTypes() {
        return new Object[][]{{"text/plain", true}, {"TEXT/PLAIN; charset=utf-8", true},
                {"application/x-www-form-urlencoded", true}, {"application/json", false}, {"application/xml", false},
                {"", false}, {null, false}};
    }

    @Test(dataProvider = "textMediaTypes")
    public void testIsTextMediaType(String contentType, boolean expected) {
        assertEquals(AbstractPayloadBuilder.isTextMediaType(contentType), expected);
    }

    @DataProvider(name = "jsonOrUnknownMediaTypes")
    public Object[][] jsonOrUnknownMediaTypes() {
        return new Object[][]{{"application/json", true}, {"application/vnd.api+json; charset=utf-8", true},
                {"application/x-unknown", true}, {"", true}, {null, true}, {"text/plain", false},
                {"application/xml", false}, {"application/x-www-form-urlencoded", false},
                {"application/octet-stream", false}};
    }

    @Test(dataProvider = "jsonOrUnknownMediaTypes")
    public void testIsJsonOrUnknownMediaType(String contentType, boolean expected) {
        assertEquals(AbstractPayloadBuilder.isJsonOrUnknownMediaType(contentType), expected);
    }

    @Test
    public void testIsSubtypeOfAllowedTypeLooksThroughReferences() {
        Type xmlAlias = TypeCreator.createTypeReferenceType("Doc", null, PredefinedTypes.TYPE_XML, false);
        Type nilableAlias = TypeCreator.createUnionType(xmlAlias, PredefinedTypes.TYPE_NULL);
        assertTrue(AbstractPayloadBuilder.isSubtypeOfAllowedType(nilableAlias,
                PredefinedTypes.TYPE_XML.getTag()));
        assertFalse(AbstractPayloadBuilder.isSubtypeOfAllowedType(nilableAlias,
                PredefinedTypes.TYPE_STRING.getTag()));
    }

    @Test
    public void testGetCharset() {
        assertNull(XmlDataSourceBuilder.getCharset(null));
        assertNull(XmlDataSourceBuilder.getCharset("text/plain"));
        assertNull(XmlDataSourceBuilder.getCharset("text/plain; charset=utf-8"));
        assertNull(XmlDataSourceBuilder.getCharset("text/plain; charset=no-such-charset"));
        assertEquals(XmlDataSourceBuilder.getCharset("text/plain; charset=\"ISO-8859-1\""),
                StandardCharsets.ISO_8859_1);
    }

    @Test
    public void testContainsRecordType() {
        Type record = TypeCreator.createRecordType("R", null, 0, false, 0);
        assertTrue(JsonPayloadBuilder.containsRecordType(record));
        assertTrue(JsonPayloadBuilder.containsRecordType(TypeCreator.createArrayType(record)));
        assertTrue(JsonPayloadBuilder.containsRecordType(TypeCreator.createMapType(record)));
        assertTrue(JsonPayloadBuilder.containsRecordType(
                TypeCreator.createUnionType(PredefinedTypes.TYPE_STRING, TypeCreator.createArrayType(record))));
        assertTrue(JsonPayloadBuilder.containsRecordType(
                TypeCreator.createTupleType(List.of(PredefinedTypes.TYPE_INT, record))));
        assertTrue(JsonPayloadBuilder.containsRecordType(
                TypeCreator.createTupleType(List.of(PredefinedTypes.TYPE_INT), record, 0, false)));
        assertFalse(JsonPayloadBuilder.containsRecordType(PredefinedTypes.TYPE_STRING));
        assertFalse(JsonPayloadBuilder.containsRecordType(TypeCreator.createArrayType(PredefinedTypes.TYPE_INT)));
        assertFalse(JsonPayloadBuilder.containsRecordType(
                TypeCreator.createTupleType(List.of(PredefinedTypes.TYPE_INT), PredefinedTypes.TYPE_STRING, 0,
                        false)));
    }

    @Test
    public void testStringPayloadAcceptedTypes() {
        assertTrue(StringPayloadBuilder.accepts(PredefinedTypes.TYPE_STRING));
        assertTrue(StringPayloadBuilder.accepts(PredefinedTypes.TYPE_STRING_CHAR));
        assertTrue(StringPayloadBuilder.accepts(TypeCreator.createMapType(PredefinedTypes.TYPE_STRING)));
        assertTrue(StringPayloadBuilder.accepts(TypeCreator.createArrayType(PredefinedTypes.TYPE_BYTE)));
        assertTrue(StringPayloadBuilder.accepts(
                TypeCreator.createUnionType(PredefinedTypes.TYPE_NULL, PredefinedTypes.TYPE_STRING)));
        assertFalse(StringPayloadBuilder.accepts(PredefinedTypes.TYPE_INT));
        assertFalse(StringPayloadBuilder.accepts(PredefinedTypes.TYPE_XML));
        assertFalse(StringPayloadBuilder.accepts(TypeCreator.createArrayType(PredefinedTypes.TYPE_INT)));
        assertFalse(StringPayloadBuilder.accepts(TypeCreator.createRecordType("R", null, 0, false, 0)));
        assertFalse(StringPayloadBuilder.accepts(
                TypeCreator.createUnionType(PredefinedTypes.TYPE_INT, PredefinedTypes.TYPE_XML)));
    }

    @Test
    public void testGetNonNilableType() {
        Type nilable = TypeCreator.createUnionType(PredefinedTypes.TYPE_NULL, PredefinedTypes.TYPE_STRING);
        assertEquals(AbstractPayloadBuilder.getNonNilableType(nilable).getTag(),
                PredefinedTypes.TYPE_STRING.getTag());
        Type two = TypeCreator.createUnionType(PredefinedTypes.TYPE_INT, PredefinedTypes.TYPE_STRING);
        assertEquals(AbstractPayloadBuilder.getNonNilableType(two), two);
    }
}
