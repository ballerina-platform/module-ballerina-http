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
import ballerina/io;
import ballerina/lang.runtime;
import ballerina/test;

const int STREAM_CLOSE_WARM_UP_CALLS = 3;
const int STREAM_CLOSE_CALLS = 20;
// Unreleased, each closed stream keeps up to the 2 MB that is queued before reading pauses: about 40 MB.
const int STREAM_CLOSE_MAX_GROWTH = 16 * 1024 * 1024;

final http:Client streamCloseClient = check new (string `localhost:${streamCloseReleaseTestPort}`);

service /streamClose on new http:Listener(streamCloseReleaseTestPort) {

    resource function get big() returns http:Response {
        return jsonResponse(fill("", "", "a"));
    }
}

@test:Config {groups: ["streamCloseRelease"]}
function testClosingStreamEarlyReleasesUnreadBody() returns error? {
    check readFirstChunksAndClose(STREAM_CLOSE_WARM_UP_CALLS);
    int before = usedDirectMemory();
    test:assertTrue(before >= 0, "The default allocator does not report its memory");

    check readFirstChunksAndClose(STREAM_CLOSE_CALLS);

    int growth = usedDirectMemory() - before;
    test:assertTrue(growth < STREAM_CLOSE_MAX_GROWTH,
            string `Direct memory grew by ${growth} bytes after ${STREAM_CLOSE_CALLS} streams closed early`);
    // The connections were drained, so the client still works.
    http:Response response = check streamCloseClient->get("/streamClose/big");
    test:assertEquals(response.statusCode, 200);
}

function readFirstChunksAndClose(int calls) returns error? {
    foreach int i in 0 ..< calls {
        http:Response response = check streamCloseClient->get("/streamClose/big");
        stream<byte[], io:Error?> body = check response.getByteStream();
        record {|byte[] value;|}? first = check body.next();
        test:assertTrue(first is record {|byte[] value;|}, "The body must start before the stream is closed");
        check body.close();
    }
    // Lets the rest of each body arrive and be released.
    runtime:sleep(2);
}
