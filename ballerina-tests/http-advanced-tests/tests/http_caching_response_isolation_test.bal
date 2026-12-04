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
import ballerina/test;

final http:Client cacheIsolationClient = check new ("http://localhost:" + cachingTestPort5.toString(),
    httpVersion = http:HTTP_1_1);

listener http:Listener cacheIsolationListener = new (cachingTestPort5, httpVersion = http:HTTP_1_1);

isolated int cacheIsolationOriginHits = 0;

service /cacheIsolation on cacheIsolationListener {

    isolated resource function get [string name]() returns http:Response {
        int hits;
        lock {
            cacheIsolationOriginHits += 1;
            hits = cacheIsolationOriginHits;
        }
        http:Response res = new;
        http:ResponseCacheControl resCC = new;
        resCC.maxAge = 60;
        resCC.isPrivate = false;
        res.cacheControl = resCC;
        res.setETag(name);
        res.setHeader("x-origin-hit", hits.toString());
        res.setTextPayload("cached " + name);
        return res;
    }
}

@test:Config {}
function testCallerChangesDoNotLeakIntoCachedResponse() returns error? {
    http:Response first = check cacheIsolationClient->get("/cacheIsolation/mutate");
    string originHit = check first.getHeader("x-origin-hit");
    first.setHeader("x-caller-change", "first");
    first.setTextPayload("changed by the first caller");

    http:Response second = check cacheIsolationClient->get("/cacheIsolation/mutate");
    test:assertFalse(first === second, msg = "Cache hit returned the caller's response object");
    test:assertEquals(check second.getHeader("x-origin-hit"), originHit, msg = "Expected a cache hit");
    test:assertFalse(second.hasHeader("x-caller-change"), msg = "Caller's header change leaked into the cache");
    test:assertEquals(check second.getTextPayload(), "cached mutate");
    second.setHeader("x-caller-change", "second");
    second.setTextPayload("changed by the second caller");

    http:Response third = check cacheIsolationClient->get("/cacheIsolation/mutate");
    test:assertFalse(second === third, msg = "Two cache hits returned the same response object");
    test:assertEquals(check third.getHeader("x-origin-hit"), originHit, msg = "Expected a cache hit");
    test:assertFalse(third.hasHeader("x-caller-change"), msg = "Caller's header change leaked into the cache");
    test:assertEquals(check third.getTextPayload(), "cached mutate");
    test:assertEquals(check third.getHeader("content-type"), "text/plain");
}

@test:Config {}
function testConcurrentCacheHitsGetDistinctResponses() returns error? {
    http:Response primed = check cacheIsolationClient->get("/cacheIsolation/concurrent");
    string originHit = check primed.getHeader("x-origin-hit");

    future<http:Response|error>[] futures = [];
    foreach int i in 0 ..< 10 {
        future<http:Response|error> f = start getConcurrentCacheIsolationResponse();
        futures.push(f);
    }
    http:Response[] responses = [];
    foreach future<http:Response|error> f in futures {
        http:Response response = check wait f;
        responses.push(response);
    }

    foreach int i in 0 ..< responses.length() {
        test:assertEquals(check responses[i].getHeader("x-origin-hit"), originHit, msg = "Expected a cache hit");
        test:assertEquals(check responses[i].getTextPayload(), "cached concurrent");
        foreach int j in i + 1 ..< responses.length() {
            test:assertFalse(responses[i] === responses[j], msg = "Concurrent cache hits shared a response object");
        }
    }
}

isolated function getConcurrentCacheIsolationResponse() returns http:Response|error {
    return cacheIsolationClient->get("/cacheIsolation/concurrent");
}
