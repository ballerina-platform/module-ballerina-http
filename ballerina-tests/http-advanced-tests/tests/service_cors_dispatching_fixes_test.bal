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
// KIND, either express or implied. See the License for the
// specific language governing permissions and limitations
// under the License.

import ballerina/http;
import ballerina/http_test_common as common;
import ballerina/test;

listener http:Listener corsDispatchingFixesEP = new (corsAndDispatchingFixesTestPort, httpVersion = http:HTTP_1_1);
final http:Client corsDispatchingFixesClient = check new ("http://localhost:" + corsAndDispatchingFixesTestPort.toString(),
    httpVersion = http:HTTP_1_1);

@http:ServiceConfig {cors: {allowOrigins: ["http://a.com"], allowHeaders: ["X-A", "X-B"]}}
service /cors on corsDispatchingFixesEP {
    resource function get c() returns string => "cors";
}

@http:ServiceConfig {cors: {allowOrigins: ["http://a.com"], maxAge: 30}}
service /corsAge on corsDispatchingFixesEP {
    resource function get c() returns string => "cors";
}

service /store on corsDispatchingFixesEP {
    resource function get x() returns string => "store-x";

    resource function get albums() returns string => "albums";

    @http:ResourceConfig {consumes: ["application/octet-stream"]}
    resource function post octet() returns string => "accepted";

    @http:ResourceConfig {produces: ["text/plain"]}
    resource function get prod() returns string => "produced";

    resource function get foo\*() returns string => "literal foo*";
}

service /b\u{E9} on corsDispatchingFixesEP {
    resource function get x() returns string => "accent-x";

    resource function get caf\u{E9}() returns string => "cafe";
}

// A request without Content-Type is application/octet-stream (spec 6.3 rule 4.2)
@test:Config {}
function testNoContentTypeIsOctetStream() returns error? {
    http:Request req = new;
    http:Response response = check corsDispatchingFixesClient->execute("POST", "/store/octet", req);
    test:assertEquals(response.statusCode, 201);
    test:assertEquals(check response.getTextPayload(), "accepted");
}

@test:Config {}
function testCorsResponsesCarryVaryOrigin() returns error? {
    http:Response simple = check corsDispatchingFixesClient->get("/cors/c", {[common:ORIGIN]: "http://a.com"});
    test:assertEquals(simple.statusCode, 200);
    test:assertEquals(check simple.getHeader("vary"), "Origin");

    http:Response preflight = check corsDispatchingFixesClient->options("/cors/c", {
        [common:ORIGIN]: "http://a.com",
        [common:ACCESS_CONTROL_REQUEST_METHOD]: "GET"
    });
    test:assertEquals(preflight.statusCode, 204);
    test:assertEquals(check preflight.getHeader("vary"), "Origin");
}

@test:Config {}
function testPreflightWithoutMaxAgeHasNoMaxAgeHeader() returns error? {
    http:Response response = check corsDispatchingFixesClient->options("/cors/c", {
        [common:ORIGIN]: "http://a.com",
        [common:ACCESS_CONTROL_REQUEST_METHOD]: "GET"
    });
    test:assertEquals(check response.getHeader(common:ACCESS_CONTROL_ALLOW_ORIGIN), "http://a.com");
    test:assertFalse(response.hasHeader(common:ACCESS_CONTROL_MAX_AGE));

    http:Response withAge = check corsDispatchingFixesClient->options("/corsAge/c", {
        [common:ORIGIN]: "http://a.com",
        [common:ACCESS_CONTROL_REQUEST_METHOD]: "GET"
    });
    test:assertEquals(check withAge.getHeader(common:ACCESS_CONTROL_MAX_AGE), "30");
}

@test:Config {}
function testPreflightRequestHeadersWithSpaces() returns error? {
    http:Response response = check corsDispatchingFixesClient->options("/cors/c", {
        [common:ORIGIN]: "http://a.com",
        [common:ACCESS_CONTROL_REQUEST_METHOD]: "GET",
        [common:ACCESS_CONTROL_REQUEST_HEADERS]: "X-A, X-B"
    });
    test:assertEquals(response.statusCode, 204);
    test:assertEquals(check response.getHeader(common:ACCESS_CONTROL_ALLOW_ORIGIN), "http://a.com");
    test:assertEquals(check response.getHeader(common:ACCESS_CONTROL_ALLOW_HEADERS), "X-A, X-B");
}

@test:Config {}
function testInboundAllowHeaderDoesNotAnswerUnmatchedOptions() returns error? {
    http:Response plain = check corsDispatchingFixesClient->options("/store/nothing");
    test:assertEquals(plain.statusCode, 404);
    http:Response withAllow = check corsDispatchingFixesClient->options("/store/nothing", {"Allow": "X"});
    test:assertEquals(withAllow.statusCode, 404);
}

@test:Config {}
function testAcceptTypeWildcardIsCaseInsensitive() returns error? {
    foreach string accept in ["Text/*", "text/*", "TEXT/PLAIN", "image/png, */*"] {
        http:Response response = check corsDispatchingFixesClient->get("/store/prod", {"Accept": accept});
        test:assertEquals(response.statusCode, 200, msg = accept);
    }
    http:Response response = check corsDispatchingFixesClient->get("/store/prod", {"Accept": "image/*"});
    test:assertEquals(response.statusCode, 406);
}

@test:Config {}
function testOptionsOnBasePathWithQuery() returns error? {
    http:Response response = check corsDispatchingFixesClient->options("/store/x?x=1");
    test:assertEquals(response.statusCode, 204);
    test:assertEquals(check response.getHeader("allow"), "GET, OPTIONS");
}

@test:Config {}
function testEmptyPathSegmentsAreIgnored() returns error? {
    foreach string path in ["//store/x", "/store//albums", "/store/x/"] {
        http:Response response = check corsDispatchingFixesClient->get(path);
        test:assertEquals(response.statusCode, 200, msg = path);
    }
}

@test:Config {}
function testNonAsciiLiteralsMatchEveryEncoding() returns error? {
    foreach string path in ["/b%C3%A9/x", "/b%c3%a9/x", "/b\u{E9}/x"] {
        http:Response response = check corsDispatchingFixesClient->get(path);
        test:assertEquals(response.statusCode, 200, msg = path);
        test:assertEquals(check response.getTextPayload(), "accent-x");
    }
    foreach string path in ["/b%C3%A9/caf%C3%A9", "/b%c3%a9/caf%c3%a9", "/b\u{E9}/caf\u{E9}"] {
        http:Response response = check corsDispatchingFixesClient->get(path);
        test:assertEquals(response.statusCode, 200, msg = path);
        test:assertEquals(check response.getTextPayload(), "cafe");
    }
}

@test:Config {}
function testLiteralEndingWithStarIsNotAPrefixWildcard() returns error? {
    http:Response exact = check corsDispatchingFixesClient->get("/store/foo*");
    test:assertEquals(exact.statusCode, 200);
    test:assertEquals(check exact.getTextPayload(), "literal foo*");
    http:Response other = check corsDispatchingFixesClient->get("/store/foobar");
    test:assertEquals(other.statusCode, 404);
}

@http:ServiceConfig {cors: {allowOrigins: ["http://a.com"], maxAge: 0.5}}
service /corsHalf on corsDispatchingFixesEP {
    resource function get c() returns string => "cors";
}

@http:ServiceConfig {cors: {allowOrigins: ["http://a.com"], maxAge: 1.5}}
service /corsOneHalf on corsDispatchingFixesEP {
    resource function get c() returns string => "cors";
}

@http:ServiceConfig {cors: {allowOrigins: ["http://a.com"], maxAge: -0.5}}
service /corsNegativeHalf on corsDispatchingFixesEP {
    resource function get c() returns string => "cors";
}

// maxAge is rounded to whole seconds, half to even, and a negative value means "not set" (spec 6.6)
@test:Config {}
function testFractionalMaxAge() returns error? {
    map<string> headers = {
        [common:ORIGIN]: "http://a.com",
        [common:ACCESS_CONTROL_REQUEST_METHOD]: "GET"
    };
    http:Response half = check corsDispatchingFixesClient->options("/corsHalf/c", headers);
    test:assertEquals(check half.getHeader(common:ACCESS_CONTROL_MAX_AGE), "0");
    http:Response oneHalf = check corsDispatchingFixesClient->options("/corsOneHalf/c", headers);
    test:assertEquals(check oneHalf.getHeader(common:ACCESS_CONTROL_MAX_AGE), "2");
    http:Response negative = check corsDispatchingFixesClient->options("/corsNegativeHalf/c", headers);
    test:assertFalse(negative.hasHeader(common:ACCESS_CONTROL_MAX_AGE));
}

// The response of a CORS-enabled resource varies on Origin even when the request has none (spec 6.6 rule 7)
@test:Config {}
function testVaryOriginWithoutOriginHeader() returns error? {
    http:Response response = check corsDispatchingFixesClient->get("/cors/c");
    test:assertEquals(response.statusCode, 200);
    test:assertEquals(check response.getHeader("vary"), "Origin");
    test:assertFalse(response.hasHeader(common:ACCESS_CONTROL_ALLOW_ORIGIN));
}

service /mx on corsDispatchingFixesEP {
    resource function get t/[string person]/u(http:Request req) returns string {
        map<any> params = req.getMatrixParams("/mx/t/" + person);
        return string `age=${params["age"].toString()}`;
    }
}

service /proxy on corsDispatchingFixesEP {
    resource function get [string... segments]() returns string => string:'join("|", ...segments);
}

// Matrix parameters are found when the request has empty path segments (they are ignored, spec 6.1 rule 4)
@test:Config {}
function testMatrixParamsWithEmptyPathSegments() returns error? {
    foreach string path in ["/mx/t/john;age=10/u", "//mx/t/john;age=10/u", "/mx//t/john;age=10/u"] {
        http:Response response = check corsDispatchingFixesClient->get(path);
        test:assertEquals(response.statusCode, 200, msg = path);
        test:assertEquals(check response.getTextPayload(), "age=10", msg = path);
    }
}

// A rest parameter receives the segments of the normalized path: an empty segment, as in `http://host`, is dropped.
// This pins the behaviour so that a change to it is deliberate.
@test:Config {}
function testRestParamIgnoresEmptyPathSegments() returns error? {
    http:Response response = check corsDispatchingFixesClient->get("/proxy/http://host/x");
    test:assertEquals(response.statusCode, 200);
    test:assertEquals(check response.getTextPayload(), "http:|host|x");
}
