// Copyright (c) 2026, WSO2 LLC. (http://www.wso2.org) All Rights Reserved.
//
// WSO2 LLC. licenses this file to you under the Apache License,
// Version 2.0 (the "License"); you may not use this file except
// in compliance with the License.
// You may obtain a copy of the License at
//
// http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing,
// software distributed under the License is distributed on an
// "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
// KIND, either express or implied.  See the License for the
// specific language governing permissions and limitations
// under the License.


import ballerina/http;
import ballerina/lang.runtime;
import ballerina/mime;
import ballerina/test;

final http:Client cacheRevalidationClient = check new ("http://localhost:" + cachingTestPort5.toString(),
    httpVersion = http:HTTP_1_1, timeout = 10);

final http:Client cacheRevalidationRfcClient = check new ("http://localhost:" + cachingTestPort5.toString(),
    httpVersion = http:HTTP_1_1, timeout = 10, cache = {policy: http:RFC_7234});

isolated map<int> cacheRevalidationOriginHits = {};

isolated function recordCacheRevalidationOriginHit(string name) returns int {
    lock {
        int hits = (cacheRevalidationOriginHits[name] ?: 0) + 1;
        cacheRevalidationOriginHits[name] = hits;
        return hits;
    }
}

isolated function getCacheRevalidationOriginHits(string name) returns int {
    lock {
        return cacheRevalidationOriginHits[name] ?: 0;
    }
}

service /cacheRevalidation on cacheIsolationListener {

    // The first request gets a full response that is fresh for 1 second. Later requests get a 304 that extends the
    // freshness to 60 seconds and carries a new x-version header. The `none` resource sends no validators, and the
    // `nostore` resource sends no-store with its 304.
    isolated resource function get validate/[string name]() returns http:Response {
        int hits = recordCacheRevalidationOriginHit(name);
        http:Response res = new;
        http:ResponseCacheControl resCC = new;
        resCC.isPrivate = false;
        resCC.maxAge = hits == 1 ? 1 : 60;
        resCC.noStore = name == "nostore" && hits > 1;
        res.cacheControl = resCC;
        if name != "none" {
            res.setHeader("etag", name == "weak" ? "W/\"v1\"" : "\"v1\"");
        }
        res.setHeader("x-version", hits.toString());
        if hits == 1 {
            res.setTextPayload("revalidated " + name);
        } else {
            res.statusCode = http:STATUS_NOT_MODIFIED;
        }
        return res;
    }

    isolated resource function get multipart() returns http:Response {
        _ = recordCacheRevalidationOriginHit("multipart");
        http:Response res = new;
        http:ResponseCacheControl resCC = new;
        resCC.isPrivate = false;
        resCC.maxAge = 60;
        res.cacheControl = resCC;
        res.setETag("multipart");
        mime:Entity textPart = new;
        textPart.setText("part one");
        mime:Entity jsonPart = new;
        jsonPart.setJson({part: 2});
        res.setBodyParts([textPart, jsonPart], mime:MULTIPART_MIXED);
        return res;
    }
}

http:Service cacheOriginDownService = service object {
    resource function get [string name]() returns http:Response {
        http:Response res = new;
        http:ResponseCacheControl resCC = new;
        resCC.isPrivate = false;
        resCC.maxAge = 1;
        resCC.mustRevalidate = name == "mustRevalidate";
        res.cacheControl = resCC;
        res.setETag(name);
        res.setTextPayload("origin " + name);
        return res;
    }
};

@test:Config {}
function testRevalidationWithStrongETagUpdatesCachedResponse() returns error? {
    check assertRevalidationUpdatesCachedResponse(cacheRevalidationClient, "strong");
}

@test:Config {}
function testRevalidationWithWeakETagUpdatesCachedResponse() returns error? {
    check assertRevalidationUpdatesCachedResponse(cacheRevalidationClient, "weak");
}

@test:Config {}
function testRevalidationWithoutValidatorsUpdatesCachedResponse() returns error? {
    check assertRevalidationUpdatesCachedResponse(cacheRevalidationRfcClient, "none");
}

function assertRevalidationUpdatesCachedResponse(http:Client cachingClient, string name) returns error? {
    string path = "/cacheRevalidation/validate/" + name;
    http:Response first = check cachingClient->get(path);
    test:assertEquals(check first.getHeader("x-version"), "1");

    runtime:sleep(2);
    http:Response validated = check cachingClient->get(path);
    test:assertEquals(getCacheRevalidationOriginHits(name), 2, msg = "Expected a validation request");
    test:assertEquals(validated.statusCode, http:STATUS_OK);
    test:assertEquals(check validated.getHeader("x-version"), "2");
    test:assertEquals(check validated.getTextPayload(), "revalidated " + name);
    int age = check int:fromString(check validated.getHeader("age"));
    test:assertTrue(age <= 1, msg = "The validated response kept the Age from before the validation: " +
            age.toString());

    // Longer than the max-age of the first response, but within the max-age sent with the 304.
    runtime:sleep(2);
    http:Response hit = check cachingClient->get(path);
    test:assertEquals(getCacheRevalidationOriginHits(name), 2, msg = "Expected a cache hit after the validation");
    test:assertEquals(check hit.getHeader("x-version"), "2");
    test:assertEquals(check hit.getTextPayload(), "revalidated " + name);
}

@test:Config {}
function testNoStoreRevalidationRemovesCachedResponse() returns error? {
    string path = "/cacheRevalidation/validate/nostore";
    http:Response first = check cacheRevalidationClient->get(path);
    test:assertEquals(check first.getTextPayload(), "revalidated nostore");

    runtime:sleep(2);
    http:Response validated = check cacheRevalidationClient->get(path);
    test:assertEquals(getCacheRevalidationOriginHits("nostore"), 2, msg = "Expected a validation request");
    test:assertEquals(check validated.getTextPayload(), "revalidated nostore");

    http:Response|error afterNoStore = cacheRevalidationClient->get(path);
    test:assertEquals(getCacheRevalidationOriginHits("nostore"), 3,
            msg = "A response the 304 marked no-store was served from the cache");
    if afterNoStore is http:Response {
        test:assertFalse(afterNoStore.hasHeader("age"), msg = "A no-store response was served from the cache");
    }
}

@test:Config {}
function testConcurrentRevalidationsAndCacheHits() returns error? {
    string path = "/cacheRevalidation/validate/concurrent";
    http:Response first = check cacheRevalidationClient->get(path);
    test:assertEquals(check first.getTextPayload(), "revalidated concurrent");
    runtime:sleep(2);

    future<http:Response|error>[] futures = [];
    foreach int i in 0 ..< 10 {
        future<http:Response|error> f = start getCacheRevalidationResponse(path);
        futures.push(f);
    }
    foreach future<http:Response|error> f in futures {
        http:Response response = check wait f;
        test:assertEquals(response.statusCode, http:STATUS_OK);
        test:assertEquals(check response.getTextPayload(), "revalidated concurrent");
        test:assertNotEquals(check response.getHeader("x-version"), "1");
    }
}

isolated function getCacheRevalidationResponse(string path) returns http:Response|error {
    return cacheRevalidationClient->get(path);
}

@test:Config {}
function testCachedMultipartResponseKeepsBodyParts() returns error? {
    foreach int i in 0 ..< 3 {
        http:Response response = check cacheRevalidationClient->get("/cacheRevalidation/multipart");
        mime:Entity[] parts = check response.getBodyParts();
        test:assertEquals(parts.length(), 2, msg = "Unexpected number of body parts in response " + i.toString());
        test:assertEquals(check parts[0].getText(), "part one");
        test:assertEquals(check parts[1].getJson(), {part: 2});
        parts[0].setText("changed by the caller");
    }
    test:assertEquals(getCacheRevalidationOriginHits("multipart"), 1, msg = "Expected cache hits");
}

@test:Config {}
function testResponseWithUnreadablePayloadIsNotCached() returns error? {
    check startChunkedResponseServer(cachingTestPort7);
    error? result = assertTruncatedResponsesAreNotCached();
    check stopChunkedResponseServer(cachingTestPort7);
    return result;
}

function assertTruncatedResponsesAreNotCached() returns error? {
    // The server closes the connection after the chunks, so the body cannot be read. Its 200 is cacheable by policy.
    http:Client cachingClient = check new ("http://localhost:" + cachingTestPort7.toString(),
        httpVersion = http:HTTP_1_1, timeout = 10, cache = {policy: http:RFC_7234});
    foreach int i in 0 ..< 2 {
        http:Response|error response = cachingClient->get("/chunks/400,400?truncate=true");
        if response is http:Response {
            test:assertFalse(response.hasHeader("age"), msg = "The truncated response was served from the cache");
            test:assertTrue(response.getBinaryPayload() is error, msg = "Expected the payload read to fail");
        }
    }
}

@test:Config {}
function testStaleResponseServedWhenOriginIsDown() returns error? {
    http:Listener origin = check new (cachingTestPort6, httpVersion = http:HTTP_1_1);
    check origin.attach(cacheOriginDownService, "/origin");
    check origin.'start();
    http:Client cachingClient = check new ("http://localhost:" + cachingTestPort6.toString(),
        httpVersion = http:HTTP_1_1, timeout = 5);
    http:Response stale = check cachingClient->get("/origin/stale");
    test:assertEquals(check stale.getTextPayload(), "origin stale");
    http:Response mustRevalidate = check cachingClient->get("/origin/mustRevalidate");
    test:assertEquals(check mustRevalidate.getTextPayload(), "origin mustRevalidate");
    check origin.immediateStop();

    runtime:sleep(2);
    stale = check cachingClient->get("/origin/stale");
    test:assertEquals(check stale.getTextPayload(), "origin stale");
    test:assertTrue((check stale.getHeader("warning")).startsWith("111 "), msg = "Expected the 111 warning");
    http:Response|error mustRevalidateResult = cachingClient->get("/origin/mustRevalidate");
    test:assertTrue(mustRevalidateResult is error, msg = "A must-revalidate response was served without validation");
}
