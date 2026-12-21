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

// The client resets the stream of a call that times out.
final http:Client http2ResetStreamClient = check new (string `localhost:${http2ClientResetTestPort}`,
    http2Settings = {http2PriorKnowledge: true}, timeout = 1);

service /resetStream on new http:Listener(http2ClientResetTestPort) {

    resource function get slow() returns string {
        runtime:sleep(3);
        return "slow";
    }

    // Returns the client's port, which identifies the connection the call came on.
    resource function get port(http:Caller caller) returns error? {
        check caller->respond(caller.remoteAddress.port);
    }
}

@test:Config {groups: ["http2ResetStream"]}
function testClientResetLeavesConnectionUsable() returns error? {
    int connection = check http2ResetStreamClient->/resetStream/port;

    string|error timedOut = http2ResetStreamClient->/resetStream/slow;
    test:assertTrue(timedOut is http:IdleTimeoutError, "The slow call must time out and reset its stream");

    // Sent at once, and served on the same connection.
    int connectionAfterReset = check http2ResetStreamClient->/resetStream/port;
    test:assertEquals(connectionAfterReset, connection, "The reset of one call closed the connection");

    // The resource of the reset call returns its response to the closed stream.
    runtime:sleep(3);
    int connectionAfterResponse = check http2ResetStreamClient->/resetStream/port;
    test:assertEquals(connectionAfterResponse, connection, "Responding to a reset stream closed the connection");
}
