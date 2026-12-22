// Copyright (c) 2026, WSO2 LLC. (http://www.wso2.com).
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

// Four times the default stream window of 65535 bytes.
const int CONNECTION_WINDOW_BODY_SIZE = 262144;

listener http:Listener http2ConnectionWindowListener = new (http2ConnectionWindowTestPort);

final http:Client http2ConnectionWindowClient = check new (string `http://localhost:${http2ConnectionWindowTestPort}`,
    http2Settings = {http2PriorKnowledge: true}, timeout = 5, poolConfig = {});

final readonly & byte[] connectionWindowBody = createConnectionWindowBody();

isolated function createConnectionWindowBody() returns readonly & byte[] {
    byte[] body = [];
    body.setLength(CONNECTION_WINDOW_BODY_SIZE);
    return body.cloneReadOnly();
}

service /connectionWindow on http2ConnectionWindowListener {

    resource function get data(http:Caller caller) returns error? {
        http:Response response = new;
        response.setBinaryPayload(connectionWindowBody);
        response.setHeader("x-client-port", caller.remoteAddress.port.toString());
        check caller->respond(response);
    }
}

@test:Config {groups: ["http2ConnectionWindow"]}
function testUnreadResponseDoesNotBlockOtherCallsOnItsConnection() returns error? {
    // Never read, so its stream keeps a full stream window of data unconsumed on the connection.
    http:Response unread = check http2ConnectionWindowClient->get("/connectionWindow/data");
    http:Response second = check http2ConnectionWindowClient->get("/connectionWindow/data");
    byte[] payload = check second.getBinaryPayload();
    test:assertEquals(payload.length(), CONNECTION_WINDOW_BODY_SIZE);
    test:assertEquals(check second.getHeader("x-client-port"), check unread.getHeader("x-client-port"),
        "Both calls must share one connection");
}
