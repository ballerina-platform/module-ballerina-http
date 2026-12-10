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
import ballerina/lang.runtime;
import ballerina/test;

const int DISCARD_UPLOAD_SIZE = 2 * 1024 * 1024;
const decimal DISCARD_HOLD_SECONDS = 4;

final http:Client discardUploadHttp1Client = check new (string `localhost:${discardRequestBodyTestPort}`,
    httpVersion = http:HTTP_1_1);
final http:Client discardUploadHttp2Client = check new (string `localhost:${discardRequestBodyHttp2TestPort}`,
    http2Settings = {http2PriorKnowledge: true});

isolated boolean http2HoldReturned = false;

service /discardRequestBody on new http:Listener(discardRequestBodyTestPort, httpVersion = http:HTTP_1_1) {

    resource function post readAfterDiscard(http:Request req) returns string {
        req.discardBody();
        byte[]|http:ClientError body = req.getBinaryPayload();
        if body is byte[] {
            return string `read ${body.length()} bytes`;
        }
        error? cause = body.cause();
        return cause is error ? cause.message() : body.message();
    }
}

service /discardRequestBody on new http:Listener(discardRequestBodyHttp2TestPort) {

    // Keeps running after the discard, so the body stays unread until it returns unless it is discarded.
    resource function post hold(http:Request req) returns string {
        req.discardBody();
        runtime:sleep(DISCARD_HOLD_SECONDS);
        lock {
            http2HoldReturned = true;
        }
        return "discarded";
    }

    resource function post echo(@http:Payload string body) returns string {
        return body;
    }
}

@test:Config {groups: ["discardBody"]}
function testReadAfterDiscardBodyOfRequestFails() returns error? {
    byte[] upload = [];
    upload.setLength(DISCARD_UPLOAD_SIZE);
    // The response is still sent after the body is discarded.
    string response = check discardUploadHttp1Client->/discardRequestBody/readAfterDiscard.post(upload);
    test:assertEquals(response, "Entity body content is already released");
}

function uploadTo(http:Client uploadClient, string path, byte[] upload) returns string|error {
    return uploadClient->/discardRequestBody/[path].post(upload);
}

@test:Config {groups: ["discardBody"]}
function testDiscardBodyKeepsHttp2ConnectionUsable() returns error? {
    byte[] upload = [];
    upload.setLength(DISCARD_UPLOAD_SIZE);
    future<string|error> held = start uploadTo(discardUploadHttp2Client, "hold", upload);
    runtime:sleep(1);

    // An unread upload holds the connection's whole receive window, which this body needs too.
    string echoed = check discardUploadHttp2Client->/discardRequestBody/echo.post("ping");
    test:assertEquals(echoed, "ping");
    boolean holdReturned;
    lock {
        holdReturned = http2HoldReturned;
    }
    test:assertFalse(holdReturned, "The call waited for the resource holding the upload to return");
    string|error heldResponse = wait held;
    test:assertEquals(check heldResponse, "discarded", "The response must still be sent");
}
