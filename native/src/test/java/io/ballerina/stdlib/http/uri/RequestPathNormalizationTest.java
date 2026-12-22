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

package io.ballerina.stdlib.http.uri;

import io.ballerina.stdlib.http.api.HttpUtil;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.util.HashMap;
import java.util.Map;

import static org.testng.Assert.assertEquals;

/**
 * Tests for the normalization of the request path, the matrix parameter keys and the unescaping of the path
 * segments of a resource.
 */
public class RequestPathNormalizationTest {

    @DataProvider(name = "paths")
    public Object[][] paths() {
        return new Object[][]{
                {"/store/x", "/store/x"},
                {"//store/x", "/store/x"},
                {"/store//albums", "/store/albums"},
                {"/store///a////b/", "/store/a/b/"},
                {"/b%c3%a9/x", "/b%C3%A9/x"},
                {"/b%C3%A9/x", "/b%C3%A9/x"},
                // Raw bytes arrive as Latin-1 characters from the transport
                {"/b\u00c3\u00a9/x", "/b%C3%A9/x"},
                // A character above 255 is encoded as UTF-8
                {"/\u20ac", "/%E2%82%AC"},
                // A percent that is not an escape is kept, nothing is decoded
                {"/a%zz/%41", "/a%zz/%41"},
                {"/", "/"},
                {"", ""}
        };
    }

    @Test(dataProvider = "paths")
    public void testNormalizeRequestPath(String path, String expected) {
        assertEquals(URIUtil.normalizeRequestPath(path), expected);
    }

    @Test(description = "A path from a Ballerina string is encoded as UTF-8, so it matches the request bytes")
    public void testNormalizeUnicodePath() {
        assertEquals(URIUtil.normalizeUnicodePath("/b\u00e9"), "/b%C3%A9");
        assertEquals(URIUtil.normalizeUnicodePath("/b\u00e9"), URIUtil.normalizeRequestPath("/b\u00c3\u00a9"));
        assertEquals(URIUtil.normalizeUnicodePath("/\u20ac/x"), "/%E2%82%AC/x");
        assertEquals(URIUtil.normalizeUnicodePath("//store/%c3%a9"), "/store/%C3%A9");
        assertEquals(URIUtil.normalizeUnicodePath("/store"), "/store");
    }

    @Test(description = "Matrix parameters are stored under the path without empty segments")
    public void testMatrixParamKeysIgnoreEmptySegments() {
        for (String path : new String[]{"/mx/t/john;age=10/u", "//mx/t/john;age=10/u", "/mx//t/john;age=10/u"}) {
            Map<String, Map<String, String>> matrixParams = new HashMap<>();
            String result = URIUtil.extractMatrixParams(path, matrixParams, null);
            assertEquals(result, "/mx/t/john/u", path);
            assertEquals(matrixParams.get("/mx/t/john"), Map.of("age", "10"), path);
        }
    }

    @Test(description = "Matrix parameter keys and lookups use the upper-case form of a percent-escape")
    public void testMatrixParamKeysAndLookupIgnoreEscapeCase() {
        Map<String, Map<String, String>> matrixParams = new HashMap<>();
        String result = URIUtil.extractMatrixParams("/mx/b%c3%a9;age=10", matrixParams, null);
        assertEquals(result, "/mx/b%C3%A9");
        assertEquals(matrixParams.get("/mx/b%C3%A9"), Map.of("age", "10"));
        assertEquals(matrixParams.get("/mx"), Map.of());
    }

    @Test(description = "A handler finds the matrix parameters of a non-ASCII path in both spellings")
    public void testFindMatrixParamsOfNonAsciiPath() {
        Map<String, Map<String, String>> matrixParams = new HashMap<>();
        // The request line of /mx/b\u00e9;age=10, its bytes read one to one
        URIUtil.extractMatrixParams("/mx/b\u00c3\u00a9;age=10", matrixParams, null);
        Map<String, String> expected = Map.of("age", "10");
        assertEquals(URIUtil.findMatrixParams(matrixParams, "/mx/b\u00e9"), expected);
        assertEquals(URIUtil.findMatrixParams(matrixParams, "/mx/b\u00c3\u00a9"), expected);
        assertEquals(URIUtil.findMatrixParams(matrixParams, "/mx/b%c3%a9"), expected);
        assertEquals(URIUtil.findMatrixParams(matrixParams, "//mx/b%C3%A9"), expected);
        assertEquals(URIUtil.findMatrixParams(matrixParams, "/mx/other"), null);
    }

    @Test(description = "The root path keeps its key")
    public void testMatrixParamKeyOfRootPath() {
        Map<String, Map<String, String>> matrixParams = new HashMap<>();
        assertEquals(URIUtil.extractMatrixParams("/", matrixParams, null), "/");
        assertEquals(URIUtil.extractMatrixParams("/?a=1", new HashMap<>(), null), "/?a=1");
    }

    @Test(description = "A registered base path has no empty segments, so it matches the normalized request path")
    public void testSanitizeBasePath() {
        assertEquals(HttpUtil.sanitizeBasePath("////store"), "/store");
        assertEquals(HttpUtil.sanitizeBasePath("//store//albums/"), "/store/albums");
        assertEquals(HttpUtil.sanitizeBasePath("store"), "/store");
        assertEquals(HttpUtil.sanitizeBasePath("/"), "/");
    }

    @DataProvider(name = "segments")
    public Object[][] segments() {
        return new Object[][]{
                {"plain", "plain"},
                {"'quoted", "quoted"},
                {"foo\\;a\\=5", "foo;a=5"},
                {"caf\\u{E9}", "caf\u00e9"},
                {"\\u{1F600}", "\uD83D\uDE00"},
                // A decoded backslash is kept; a source escape only loses its backslash
                {"a\\u{5C}b", "a\\b"},
                {"a\\\\b", "a\\b"},
                // A decoded asterisk would be a rest segment, so the escape is left as it was
                {"\\u{2A}", "u{2A}"},
                {"a\\u{110000}", "au{110000}"},
                {"trailing\\", "trailing"}
        };
    }

    @Test(dataProvider = "segments")
    public void testUnescapeValue(String segment, String expected) {
        assertEquals(HttpUtil.unescapeValue(segment), expected);
    }
}
