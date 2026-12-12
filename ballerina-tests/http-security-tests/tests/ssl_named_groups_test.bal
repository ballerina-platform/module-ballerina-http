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
import ballerina/http_test_common as common;
import ballerina/jballerina.java;
import ballerina/test;

const string HYBRID_GROUP = "X25519MLKEM768";
const string CLASSICAL_GROUP = "x25519";

const int namedGroupsListenerPort = 21020;
const int namedGroupsServerPort = 21030;

final readonly & http:HttpVersion[] namedGroupsHttpVersions = [http:HTTP_1_0, http:HTTP_1_1, http:HTTP_2_0];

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

// HTTP/2 uses OpenSSL. HTTP/1.x uses JSSE, which supports the hybrid group from JDK 25.0.5 and JDK 27 on. On an older
// JDK it must still negotiate the classical group.
isolated function expectedGroup(http:HttpVersion httpVersion) returns string =>
    httpVersion == http:HTTP_2_0 || isSupportedByJsse(HYBRID_GROUP) ? HYBRID_GROUP : CLASSICAL_GROUP;

type NamedGroupsListenerCase [int, http:HttpVersion, http:ListenerSecureSocket];

function namedGroupsListeners() returns map<NamedGroupsListenerCase> {
    map<http:ListenerSecureSocket> sockets = {
        "cert and key": {key: {certFile: common:CERT_FILE, keyFile: common:KEY_FILE}},
        "keystore": {key: {path: common:KEYSTORE_PATH, password: "ballerina"}}
    };
    map<NamedGroupsListenerCase> cases = {};
    foreach http:HttpVersion httpVersion in namedGroupsHttpVersions {
        foreach [string, http:ListenerSecureSocket] [name, socket] in sockets.entries() {
            cases[string `HTTP/${httpVersion} ${name}`] =
                [namedGroupsListenerPort + cases.length(), httpVersion, socket];
        }
    }
    return cases;
}

@test:Config {groups: ["tlsNamedGroups"], dataProvider: namedGroupsListeners}
function testListenerNegotiatedGroup(int port, http:HttpVersion httpVersion, http:ListenerSecureSocket secureSocket)
        returns error? {
    http:Listener 'listener = check new (port, httpVersion = httpVersion, secureSocket = secureSocket);
    check 'listener.'start();
    string expected = expectedGroup(httpVersion);
    string|error withDefaults = negotiateWithListener(port, HYBRID_GROUP + ":" + CLASSICAL_GROUP);
    string|error withExpectedOnly = negotiateWithListener(port, expected);
    check 'listener.immediateStop();
    test:assertEquals(check withDefaults, expected);
    test:assertEquals(check withExpectedOnly, expected, "the client offers only this group");
}

type NamedGroupsClientCase [int, http:HttpVersion, http:ClientSecureSocket];

function namedGroupsClients() returns map<NamedGroupsClientCase> {
    map<http:ClientSecureSocket> sockets = {
        "cert": {cert: common:CERT_FILE},
        "cert and key": {cert: common:CERT_FILE, key: {certFile: common:CERT_FILE, keyFile: common:KEY_FILE}},
        "truststore": {cert: {path: common:TRUSTSTORE_PATH, password: "ballerina"}},
        "truststore and keystore": {
            cert: {path: common:TRUSTSTORE_PATH, password: "ballerina"},
            key: {path: common:KEYSTORE_PATH, password: "ballerina"}
        }
    };
    map<NamedGroupsClientCase> cases = {};
    foreach http:HttpVersion httpVersion in namedGroupsHttpVersions {
        foreach [string, http:ClientSecureSocket] [name, socket] in sockets.entries() {
            cases[string `HTTP/${httpVersion} ${name}`] =
                [namedGroupsServerPort + 2 * cases.length(), httpVersion, socket];
        }
    }
    return cases;
}

@test:Config {groups: ["tlsNamedGroups"], dataProvider: namedGroupsClients}
function testClientNegotiatedGroup(int port, http:HttpVersion httpVersion, http:ClientSecureSocket secureSocket)
        returns error? {
    // The truststore holds the certificate of the keystore.
    [string, string] serverIdentity = (secureSocket.cert is string) ? [common:CERT_FILE, common:KEY_FILE]
        : [common:KEYSTORE_PATH, "ballerina"];
    string expected = expectedGroup(httpVersion);
    string[] serverGroupLists = [HYBRID_GROUP + ":" + CLASSICAL_GROUP, expected];
    foreach [int, string] [i, serverGroups] in serverGroupLists.enumerate() {
        // All clients share one connection pool, so a port must not be reused for another server.
        int serverPort = port + i;
        check startNamedGroupServer(serverPort, serverGroups, serverIdentity[0], serverIdentity[1]);
        string|error response = trap callNamedGroupServer(serverPort, httpVersion, secureSocket);
        string negotiated = check stopNamedGroupServer(serverPort);
        test:assertEquals(check response, "hello");
        test:assertEquals(negotiated, expected, string `the server supports ${serverGroups}`);
    }
}

function callNamedGroupServer(int port, http:HttpVersion httpVersion, http:ClientSecureSocket secureSocket)
        returns string|error {
    http:Client 'client = check new (string `https://localhost:${port}`, httpVersion = httpVersion,
        secureSocket = secureSocket);
    return 'client->get("/");
}
