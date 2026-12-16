// Copyright (c) 2026 WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
//
// WSO2 Inc. licenses this file to you under the Apache License,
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

// Covers the case-insensitive authentication scheme (RFC 9110, section 11.1), the `WWW-Authenticate` challenges of
// `401 Unauthorized` responses (RFC 9110, section 15.5.2) and the visibility of the listener auth errors to the error
// interceptors.

const int authInterceptorListenerPort = 9495;

// Base64 of `alice:xxx`
const string ALICE_BASIC_CREDENTIAL = "YWxpY2U6eHh4";

@http:ServiceConfig {
    auth: [
        {
            fileUserStoreConfig: {},
            scopes: ["write", "update"]
        }
    ]
}
// The `Basic` challenge carries the default realm (RFC 7617, section 2).
const string BASIC_CHALLENGE = "Basic realm=\"Ballerina\"";

service /wwwAuthBasic on authListener {
    resource function get .() returns string {
        return "Hello World!";
    }
}

@http:ServiceConfig {
    auth: [
        {
            jwtValidatorConfig: {
                issuer: "wso2",
                audience: "ballerina",
                signatureConfig: {
                    trustStoreConfig: {
                        trustStore: {
                            path: TRUSTSTORE_PATH,
                            password: "ballerina"
                        },
                        certAlias: "ballerina"
                    }
                },
                scopeKey: "scp"
            },
            scopes: ["write", "update"]
        }
    ]
}
service /wwwAuthBearer on authListener {
    resource function get .() returns string {
        return "Hello World!";
    }
}

@http:ServiceConfig {
    auth: [
        {
            fileUserStoreConfig: {},
            scopes: ["write", "update"]
        },
        {
            jwtValidatorConfig: {
                issuer: "wso2",
                audience: "ballerina",
                signatureConfig: {
                    trustStoreConfig: {
                        trustStore: {
                            path: TRUSTSTORE_PATH,
                            password: "ballerina"
                        },
                        certAlias: "ballerina"
                    }
                },
                scopeKey: "scp"
            },
            scopes: ["write", "update"]
        },
        {
            fileUserStoreConfig: {},
            scopes: ["write"]
        }
    ]
}
service /wwwAuthMixed on authListener {
    resource function get .() returns string {
        return "Hello World!";
    }
}

isolated function sendRawAuthorizationRequest(string path, string? authorization) returns http:Response|http:ClientError {
    http:Client clientEP = check new ("https://localhost:" + securedListenerPort.toString(),
        secureSocket = {
            cert: {
                path: TRUSTSTORE_PATH,
                password: "ballerina"
            }
        }
    );
    if authorization is () {
        return clientEP->get(path);
    }
    return clientEP->get(path, {[http:AUTH_HEADER]: authorization});
}

isolated function assertChallenges(http:Response|http:ClientError response, string[] expected) returns error? {
    http:Response res = check response;
    test:assertEquals(res.statusCode, 401);
    test:assertEquals(check res.getHeaders("WWW-Authenticate"), expected);
}

@test:Config {}
isolated function testBasicSchemeIsCaseInsensitive() {
    foreach string scheme in ["Basic", "basic", "BASIC", "bAsIc"] {
        assertSuccess(sendRawAuthorizationRequest("/wwwAuthBasic", scheme + " " + ALICE_BASIC_CREDENTIAL));
    }
}

@test:Config {}
isolated function testBearerSchemeIsCaseInsensitive() {
    foreach string scheme in ["Bearer", "bearer", "BEARER", "bEaReR"] {
        assertSuccess(sendRawAuthorizationRequest("/wwwAuthBearer", scheme + " " + JWT1));
    }
}

@test:Config {}
isolated function testMixedConfigsSchemesAreCaseInsensitive() {
    assertSuccess(sendRawAuthorizationRequest("/wwwAuthMixed", "basic " + ALICE_BASIC_CREDENTIAL));
    assertSuccess(sendRawAuthorizationRequest("/wwwAuthMixed", "BEARER " + JWT1));
}

@test:Config {}
isolated function testInvalidCredentialWithLowerCaseSchemeIsUnauthorized() {
    // Base64 of `peter:123`
    assertUnauthorized(sendRawAuthorizationRequest("/wwwAuthBasic", "basic cGV0ZXI6MTIz"));
    assertUnauthorized(sendRawAuthorizationRequest("/wwwAuthBearer", "bearer " + ACCESS_TOKEN_3));
}

@test:Config {}
isolated function testWwwAuthenticateBasic() returns error? {
    // Invalid credentials, no Authorization header, and a scheme that is not supported by the configurations
    check assertChallenges(sendRawAuthorizationRequest("/wwwAuthBasic", "Basic cGV0ZXI6MTIz"), [BASIC_CHALLENGE]);
    check assertChallenges(sendRawAuthorizationRequest("/wwwAuthBasic", ()), [BASIC_CHALLENGE]);
    check assertChallenges(sendRawAuthorizationRequest("/wwwAuthBasic", "Bearer " + JWT1), [BASIC_CHALLENGE]);
    check assertChallenges(sendRawAuthorizationRequest("/wwwAuthBasic", "Digest abc"), [BASIC_CHALLENGE]);
}

@test:Config {}
isolated function testWwwAuthenticateBearer() returns error? {
    check assertChallenges(sendRawAuthorizationRequest("/wwwAuthBearer", "Bearer " + ACCESS_TOKEN_3), ["Bearer"]);
    check assertChallenges(sendRawAuthorizationRequest("/wwwAuthBearer", ()), ["Bearer"]);
    check assertChallenges(sendRawAuthorizationRequest("/wwwAuthBearer", "Basic " + ALICE_BASIC_CREDENTIAL),
        ["Bearer"]);
    check assertChallenges(sendRawAuthorizationRequest("/wwwAuthBearer", "Digest abc"), ["Bearer"]);
}

@test:Config {}
isolated function testWwwAuthenticateOneChallengePerScheme() returns error? {
    // The two file user store configs result in a single `Basic` challenge
    check assertChallenges(sendRawAuthorizationRequest("/wwwAuthMixed", ()), [BASIC_CHALLENGE, "Bearer"]);
    check assertChallenges(sendRawAuthorizationRequest("/wwwAuthMixed", "Basic cGV0ZXI6MTIz"),
        [BASIC_CHALLENGE, "Bearer"]);
    check assertChallenges(sendRawAuthorizationRequest("/wwwAuthMixed", "Bearer " + ACCESS_TOKEN_3),
        [BASIC_CHALLENGE, "Bearer"]);
}

@test:Config {}
isolated function testForbiddenHasNoWwwAuthenticate() returns error? {
    // `bob` is authenticated but not authorized
    http:Response res = check sendRawAuthorizationRequest("/wwwAuthBasic", "Basic Ym9iOnl5eQ==");
    test:assertEquals(res.statusCode, 403);
    test:assertFalse(res.hasHeader("WWW-Authenticate"));
}

// Error interceptors

service class AuthErrorResponseInterceptor {
    *http:ResponseErrorInterceptor;

    remote function interceptResponseError(error err, http:Response res, http:RequestContext ctx)
            returns http:NextService|error? {
        string errorType = "other";
        if err is http:ListenerAuthnError {
            errorType = "ListenerAuthnError";
            map<string|string[]>? headers = err.detail().headers;
            string|string[]? challenge = headers is map<string|string[]> ? headers["WWW-Authenticate"] : ();
            if challenge is string[] {
                res.setHeader("seen-challenges", string:'join(",", ...challenge));
            }
        } else if err is http:ListenerAuthzError {
            errorType = "ListenerAuthzError";
        }
        res.setHeader("error-type", errorType);
        return ctx.next();
    }
}

@http:ServiceConfig {
    auth: [
        {
            fileUserStoreConfig: {},
            scopes: ["write", "update"]
        },
        {
            jwtValidatorConfig: {
                issuer: "wso2",
                audience: "ballerina",
                signatureConfig: {
                    trustStoreConfig: {
                        trustStore: {
                            path: TRUSTSTORE_PATH,
                            password: "ballerina"
                        },
                        certAlias: "ballerina"
                    }
                },
                scopeKey: "scp"
            },
            scopes: ["write", "update"]
        }
    ]
}
service http:InterceptableService /authErrorInterceptor on new http:Listener(authInterceptorListenerPort) {

    public function createInterceptors() returns AuthErrorResponseInterceptor {
        return new AuthErrorResponseInterceptor();
    }

    resource function get .() returns string {
        return "Hello World!";
    }
}

isolated function sendInterceptorRequest(string? authorization) returns http:Response|http:ClientError {
    http:Client clientEP = check new ("http://localhost:" + authInterceptorListenerPort.toString());
    if authorization is () {
        return clientEP->get("/authErrorInterceptor");
    }
    return clientEP->get("/authErrorInterceptor", {[http:AUTH_HEADER]: authorization});
}

@test:Config {}
isolated function testErrorInterceptorSeesListenerAuthnError() returns error? {
    foreach string? authorization in [(), "Basic cGV0ZXI6MTIz", "bearer " + ACCESS_TOKEN_3, "Digest abc"] {
        http:Response res = check sendInterceptorRequest(authorization);
        test:assertEquals(res.statusCode, 401);
        test:assertEquals(check res.getHeader("error-type"), "ListenerAuthnError");
        test:assertEquals(check res.getHeader("seen-challenges"), BASIC_CHALLENGE + ",Bearer");
        test:assertEquals(check res.getHeaders("WWW-Authenticate"), [BASIC_CHALLENGE, "Bearer"]);
    }
}

@test:Config {}
isolated function testErrorInterceptorSeesListenerAuthzError() returns error? {
    http:Response res = check sendInterceptorRequest("basic Ym9iOnl5eQ==");
    test:assertEquals(res.statusCode, 403);
    test:assertEquals(check res.getHeader("error-type"), "ListenerAuthzError");
}
