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
import ballerina/lang.runtime;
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
    } else {
        test:assertFail("client initialization failed: " + clientResult.toString());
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

const int RETRY_TOKEN_ENDPOINT_PORT = 19397;

// A failed token request is not remembered: the next call retries it (spec 15.3, rule 2).
@test:Config {}
function testOAuth2HandlerRetriesAfterTokenEndpointComesUp() returns error? {
    http:ClientOAuth2Handler handler = new ({
        tokenUrl: "http://localhost:" + RETRY_TOKEN_ENDPOINT_PORT.toString() + "/token",
        clientId: "id",
        clientSecret: "secret"
    });
    map<string|string[]>|http:ClientAuthError first = handler.getSecurityHeaders();
    test:assertTrue(first is http:ClientAuthError, "the first call should fail while the endpoint is down");

    http:Listener tokenListener = check new (RETRY_TOKEN_ENDPOINT_PORT);
    check tokenListener.attach(service object {
        resource function post token() returns json {
            return {"access_token": "retry-token", "token_type": "bearer", "expires_in": 3600};
        }
    }, "/");
    check tokenListener.'start();
    map<string|string[]>|http:ClientAuthError second = handler.getSecurityHeaders();
    check tokenListener.gracefulStop();
    if second is map<string|string[]> {
        test:assertEquals(second["Authorization"], "Bearer retry-token");
    } else {
        test:assertFail("the second call should get a token: " + second.toString());
    }
}

const int CONCURRENT_TOKEN_ENDPOINT_PORT = 19396;
const int CONCURRENT_CALLS = 10;

isolated int grantRequestCount = 0;

isolated function nextGrantRequest() returns int {
    lock {
        grantRequestCount += 1;
        return grantRequestCount;
    }
}

// Calls that arrive together on a fresh handler send one token grant (a server that rotates refresh tokens would
// reject the others), and all of them get the token.
@test:Config {}
function testOAuth2HandlerSendsOneGrantForConcurrentFirstCalls() returns error? {
    http:Listener tokenListener = check new (CONCURRENT_TOKEN_ENDPOINT_PORT);
    check tokenListener.attach(service object {
        resource function post token() returns json {
            _ = nextGrantRequest();
            // Keeps the first grant in flight while the other calls arrive.
            runtime:sleep(1);
            return {"access_token": "concurrent-token", "token_type": "bearer", "expires_in": 3600};
        }
    }, "/");
    check tokenListener.'start();
    http:ClientOAuth2Handler handler = new ({
        tokenUrl: "http://localhost:" + CONCURRENT_TOKEN_ENDPOINT_PORT.toString() + "/token",
        clientId: "id",
        clientSecret: "secret"
    });
    future<map<string|string[]>|http:ClientAuthError>[] calls = [];
    foreach int i in 0 ..< CONCURRENT_CALLS {
        future<map<string|string[]>|http:ClientAuthError> call = start handler.getSecurityHeaders();
        calls.push(call);
    }
    foreach future<map<string|string[]>|http:ClientAuthError> call in calls {
        map<string|string[]>|http:ClientAuthError headers = check wait call;
        if headers is map<string|string[]> {
            test:assertEquals(headers["Authorization"], "Bearer concurrent-token");
        } else {
            test:assertFail("a concurrent call failed: " + headers.toString());
        }
    }
    check tokenListener.gracefulStop();
    int count;
    lock {
        count = grantRequestCount;
    }
    test:assertEquals(count, 1, "expected one token grant request");
}

// Calls that arrive together while the token endpoint is down all fail, and the next call tries again.
@test:Config {}
function testOAuth2HandlerConcurrentFirstCallsFailTogether() returns error? {
    http:ClientOAuth2Handler handler = new ({
        tokenUrl: unreachableTokenUrl,
        clientId: "id",
        clientSecret: "secret"
    });
    future<map<string|string[]>|http:ClientAuthError>[] calls = [];
    foreach int i in 0 ..< CONCURRENT_CALLS {
        future<map<string|string[]>|http:ClientAuthError> call = start handler.getSecurityHeaders();
        calls.push(call);
    }
    foreach future<map<string|string[]>|http:ClientAuthError> call in calls {
        map<string|string[]>|http:ClientAuthError headers = check wait call;
        test:assertTrue(headers is http:ClientAuthError, "expected a ClientAuthError");
    }
    test:assertTrue(handler.getSecurityHeaders() is http:ClientAuthError, "a later call still fails and does not hang");
}
