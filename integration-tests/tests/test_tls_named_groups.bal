// Copyright (c) 2026 WSO2 LLC. (http://www.wso2.com) All Rights Reserved.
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

const string HYBRID_GROUP = "X25519MLKEM768";
const string CLASSICAL_GROUP = "x25519";
const string CERT_FILE = "../ballerina-tests/resources/certsandkeys/public.crt";
const string KEY_FILE = "../ballerina-tests/resources/certsandkeys/private.key";
const int TLS_SERVICE_PORT = 9810;
const int NAMED_GROUP_SERVER_PORT = 9820;

isolated function negotiateWithListener(int port, string groups) returns string|error = @java:Method {
    'class: "io.ballerina.stdlib.http.testutils.ExternNamedGroupTestUtil"
} external;

isolated function startNamedGroupServer(int port, string groups, string certOrKeystore, string keyOrPassword)
        returns error? = @java:Method {
    'class: "io.ballerina.stdlib.http.testutils.ExternNamedGroupTestUtil"
} external;

isolated function stopNamedGroupServer(int port) returns string|error = @java:Method {
    'class: "io.ballerina.stdlib.http.testutils.ExternNamedGroupTestUtil"
} external;

isolated function isSupportedByJsse(string group) returns boolean = @java:Method {
    'class: "io.ballerina.stdlib.http.testutils.ExternNamedGroupTestUtil"
} external;

// The JVM reads `jdk.tls.namedGroups` once, so the service runs in a JVM of its own.
@test:Config {
    enable: isSupportedByJsse(HYBRID_GROUP)
}
function testHybridOnlyNamedGroupsSystemProperty() returns error? {
    foreach int port in TLS_SERVICE_PORT ... TLS_SERVICE_PORT + 2 {
        check checkPortIsFree(port);
    }
    Process process = check startProcess(check exec(javaExecutable(), {}, (),
            string `-Djdk.tls.namedGroups=${HYBRID_GROUP}`, "-jar",
            string `${temp_dir_path}/tls-service/target/bin/tls_service.jar`, string `-Cport=${TLS_SERVICE_PORT}`,
            string `-CcertFile=${CERT_FILE}`, string `-CkeyFile=${KEY_FILE}`), TLS_SERVICE_PORT + 2);
    error? result = trap checkHybridOnlyService();
    boolean hasTerminated = process.stop();
    check result;
    test:assertTrue(hasTerminated, "Process should be stopped successfully");
}

function checkHybridOnlyService() returns error? {
    http:Client controlClient = check new (string `http://localhost:${TLS_SERVICE_PORT}`);
    [int, http:HttpVersion][] endpoints = [[1, http:HTTP_1_1], [2, http:HTTP_2_0]];
    foreach [int, http:HttpVersion] [offset, httpVersion] in endpoints {
        int listenerPort = TLS_SERVICE_PORT + offset;
        foreach string groups in [HYBRID_GROUP, HYBRID_GROUP + ":" + CLASSICAL_GROUP] {
            test:assertEquals(check negotiateWithListener(listenerPort, groups), HYBRID_GROUP,
                string `HTTP/${httpVersion} listener, client with ${groups}`);
        }
        string|error classical = negotiateWithListener(listenerPort, CLASSICAL_GROUP);
        test:assertTrue(classical is error && classical.message().includes("_ALERT_"),
            string `HTTP/${httpVersion} listener must reject a client without the group`);
        string ownService = check controlClient->/call/[listenerPort](httpVersion = httpVersion);
        test:assertEquals(ownService, "hello", string `HTTP/${httpVersion} client and listener`);

        check startNamedGroupServer(NAMED_GROUP_SERVER_PORT + offset, HYBRID_GROUP, CERT_FILE, KEY_FILE);
        string|error response = controlClient->/call/[NAMED_GROUP_SERVER_PORT + offset](httpVersion = httpVersion);
        string negotiated = check stopNamedGroupServer(NAMED_GROUP_SERVER_PORT + offset);
        test:assertEquals(check response, "hello", string `HTTP/${httpVersion} client`);
        test:assertEquals(negotiated, HYBRID_GROUP, string `HTTP/${httpVersion} client`);

        // All clients share one connection pool, so a port must not be reused for another server.
        int classicalServerPort = NAMED_GROUP_SERVER_PORT + 2 + offset;
        check startNamedGroupServer(classicalServerPort, CLASSICAL_GROUP, CERT_FILE, KEY_FILE);
        response = controlClient->/call/[classicalServerPort](httpVersion = httpVersion);
        string handshake = check stopNamedGroupServer(classicalServerPort);
        test:assertTrue(response is error, string `HTTP/${httpVersion} client must reject a server without the group`);
        test:assertTrue(handshake.includes("NO_SHARED_GROUP"),
            string `HTTP/${httpVersion} client, server with ${CLASSICAL_GROUP}: ${handshake}`);
    }
}
