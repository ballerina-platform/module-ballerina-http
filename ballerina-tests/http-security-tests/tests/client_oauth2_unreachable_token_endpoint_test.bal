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

// NOTE: All the tokens/credentials used in this test are dummy tokens/credentials and used only for testing purposes.

import ballerina/http;
import ballerina/test;

// Nothing listens on this port.
const string unreachableTokenUrl = "http://localhost:19399/token";

function assertUnreachableTokenEndpoint(http:OAuth2GrantConfig grantConfig) {
    http:Client|error clientResult = trap new ("http://localhost:19398", auth = grantConfig);
    if clientResult is http:Client {
        http:Response|error response = trap clientResult->get("/");
        if response is http:ClientAuthError {
            test:assertTrue(response.message().includes("Failed to enrich request with OAuth2 token."),
                "unexpected error message: " + response.message());
        } else {
            string actual = response is error ? response.toString() : "a response with status " +
                response.statusCode.toString();
            test:assertFail("expected an http:ClientAuthError, found: " + actual);
        }
    } else if clientResult is http:ClientError {
        // Returning a `ClientError` from the initialization is also acceptable.
        return;
    } else {
        test:assertFail("client initialization panicked: " + clientResult.toString());
    }
}

@test:Config {}
function testClientCredentialsGrantUnreachableTokenEndpoint() {
    assertUnreachableTokenEndpoint({
        tokenUrl: unreachableTokenUrl,
        clientId: "id",
        clientSecret: "secret"
    });
}

@test:Config {}
function testPasswordGrantUnreachableTokenEndpoint() {
    assertUnreachableTokenEndpoint({
        tokenUrl: unreachableTokenUrl,
        username: "user",
        password: "pass",
        clientId: "id",
        clientSecret: "secret"
    });
}

@test:Config {}
function testOAuth2HandlerUnreachableTokenEndpoint() {
    http:ClientOAuth2Handler|error handler = trap new ({
        tokenUrl: unreachableTokenUrl,
        clientId: "id",
        clientSecret: "secret"
    });
    if handler is error {
        test:assertFail("handler initialization panicked: " + handler.toString());
    }
    http:Request request = new;
    http:Request|http:ClientAuthError result1 = handler->enrich(request);
    test:assertTrue(result1 is http:ClientAuthError, "enrich should return a ClientAuthError");
    map<string|string[]>|http:ClientAuthError result2 = handler.enrichHeaders({});
    test:assertTrue(result2 is http:ClientAuthError, "enrichHeaders should return a ClientAuthError");
    map<string|string[]>|http:ClientAuthError result3 = handler.getSecurityHeaders();
    test:assertTrue(result3 is http:ClientAuthError, "getSecurityHeaders should return a ClientAuthError");
}
