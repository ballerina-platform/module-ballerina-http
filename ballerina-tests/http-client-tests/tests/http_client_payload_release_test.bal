// Copyright (c) 2026 WSO2 LLC. (http://www.wso2.com).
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
import ballerina/jballerina.java;
import ballerina/test;

const int PAYLOAD_RELEASE_BODY_SIZE = 2 * 1024 * 1024;
const int PAYLOAD_RELEASE_CALLS = 20;
// The leak this guards against holds every failed body: about 40 MB for these calls.
const int PAYLOAD_RELEASE_MAX_GROWTH = 16 * 1024 * 1024;

final http:Client payloadReleaseClient = check new (string `localhost:${payloadReleaseTestPort}`);

service /payloadRelease on new http:Listener(payloadReleaseTestPort) {

    resource function get valid() returns http:Response {
        return jsonResponse(fill("{\"d\":\"", "\"}", "a"));
    }

    // The parser stops at the third byte, long before the end of the 2 MB body.
    resource function get invalid() returns http:Response {
        return jsonResponse(fill("[1,,", "", " "));
    }
}

function fill(string head, string tail, string filler) returns byte[] {
    byte[] body = head.toBytes();
    byte pad = filler.toBytes()[0];
    int padding = PAYLOAD_RELEASE_BODY_SIZE - body.length() - tail.length();
    foreach int i in 0 ..< padding {
        body.push(pad);
    }
    body.push(...tail.toBytes());
    return body;
}

function jsonResponse(byte[] body) returns http:Response {
    http:Response res = new;
    res.setBinaryPayload(body, "application/json");
    return res;
}

@test:Config {groups: ["payloadRelease"]}
function testJsonParseFailureReleasesUnreadBody() returns error? {
    // Reach the allocator's steady state with bodies that are read to the end.
    foreach int i in 0 ..< 5 {
        json _ = check payloadReleaseClient->get("/payloadRelease/valid");
    }
    int before = usedDirectMemory();
    test:assertTrue(before >= 0, "The default allocator does not report its memory");

    foreach int i in 0 ..< PAYLOAD_RELEASE_CALLS {
        json|error payload = payloadReleaseClient->get("/payloadRelease/invalid");
        test:assertTrue(payload is error, "An invalid JSON body must fail");
    }
    json _ = check payloadReleaseClient->get("/payloadRelease/valid");

    int growth = usedDirectMemory() - before;
    test:assertTrue(growth < PAYLOAD_RELEASE_MAX_GROWTH,
            string `Direct memory grew by ${growth} bytes after ${PAYLOAD_RELEASE_CALLS} failed json reads`);
}

const int TRUNCATED_DECLARED_SIZE = 2 * 1024 * 1024;
const int TRUNCATED_SENT_SIZE = 1536 * 1024;
const int TRUNCATED_WARM_UP_CALLS = 5;

final http:Client truncatedResponseClient = check new (string `localhost:${truncatedResponseReleaseTestPort}`);

@test:Config {groups: ["payloadRelease"]}
function testTruncatedJsonBodyReleasesReceivedBody() returns error? {
    check startTruncatingBackend(truncatedResponseReleaseTestPort, TRUNCATED_DECLARED_SIZE, TRUNCATED_SENT_SIZE);
    [int, int, int] [before, after, completed] = callTruncatingBackend();
    check stopTruncatingBackend(truncatedResponseReleaseTestPort);

    test:assertEquals(completed, 0, "A json read of a cut-off body must fail");
    test:assertTrue(before >= 0, "The default allocator does not report its memory");
    int growth = after - before;
    test:assertTrue(growth < PAYLOAD_RELEASE_MAX_GROWTH,
            string `Direct memory grew by ${growth} bytes after ${PAYLOAD_RELEASE_CALLS} cut-off json reads`);
}

// Returns the memory before and after the measured calls, and how many reads wrongly succeeded.
function callTruncatingBackend() returns [int, int, int] {
    int completed = 0;
    foreach int i in 0 ..< TRUNCATED_WARM_UP_CALLS {
        completed += readTruncatedJson();
    }
    int before = usedDirectMemory();
    foreach int i in 0 ..< PAYLOAD_RELEASE_CALLS {
        completed += readTruncatedJson();
    }
    return [before, usedDirectMemory(), completed];
}

function readTruncatedJson() returns int {
    json|error payload = truncatedResponseClient->get("/truncated");
    return payload is error ? 0 : 1;
}

function startTruncatingBackend(int port, int declaredLength, int sentLength) returns error? = @java:Method {
    'class: "io.ballerina.stdlib.http.testutils.ExternTruncatedResponseTestUtil"
} external;

function stopTruncatingBackend(int port) returns error? = @java:Method {
    'class: "io.ballerina.stdlib.http.testutils.ExternTruncatedResponseTestUtil"
} external;

function usedDirectMemory() returns int = @java:Method {
    'class: "io.ballerina.stdlib.http.testutils.ExternBufferPoolTestUtil"
} external;
