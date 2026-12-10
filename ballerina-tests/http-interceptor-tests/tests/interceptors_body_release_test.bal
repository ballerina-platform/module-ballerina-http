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
import ballerina/jballerina.java;
import ballerina/lang.runtime;
import ballerina/test;

const int BODY_RELEASE_DECLARED_SIZE = 2 * 1024 * 1024;
const int BODY_RELEASE_SENT_SIZE = 1536 * 1024;
const int BODY_RELEASE_WARM_UP_CALLS = 5;
const int BODY_RELEASE_CALLS = 20;
// Unreleased, the cut-off bodies of the measured calls would hold about 30 MB.
const int BODY_RELEASE_MAX_GROWTH = 12 * 1024 * 1024;

isolated int bodyReleaseNextCount = 0;
isolated int bodyReleaseRespondCount = 0;

listener http:Listener bodyReleaseListener = new (bodyReleaseTestPort, httpVersion = http:HTTP_1_1);

service class SlowBodyReleaseInterceptor {
    *http:RequestInterceptor;

    private final boolean callNext;

    function init(boolean callNext) {
        self.callNext = callNext;
    }

    // The client goes away while this sleeps, so the body fails before anything reads it.
    resource function 'default [string... path](http:RequestContext ctx)
            returns http:NextService|http:Response|error? {
        runtime:sleep(1);
        countBodyReleaseInterception(self.callNext);
        if self.callNext {
            return ctx.next();
        }
        return new http:Response();
    }
}

service http:InterceptableService /bodyReleaseNext on bodyReleaseListener {

    public function createInterceptors() returns SlowBodyReleaseInterceptor {
        return new (true);
    }

    resource function post .(@http:Payload json payload) returns string {
        return "unexpected: the body was cut off";
    }
}

service http:InterceptableService /bodyReleaseRespond on bodyReleaseListener {

    public function createInterceptors() returns SlowBodyReleaseInterceptor {
        return new (false);
    }

    resource function post .(@http:Payload json payload) returns string {
        return "unexpected: the interceptor responds";
    }
}

@test:Config {groups: ["interceptorBodyRelease"]}
function testCutOffBodyReleasedWhenInterceptorCallsNext() returns error? {
    check assertCutOffBodiesReleased("/bodyReleaseNext", true);
}

@test:Config {groups: ["interceptorBodyRelease"]}
function testCutOffBodyReleasedWhenInterceptorResponds() returns error? {
    check assertCutOffBodiesReleased("/bodyReleaseRespond", false);
}

function assertCutOffBodiesReleased(string path, boolean callNext) returns error? {
    check sendCutOffRequests(path, callNext, BODY_RELEASE_WARM_UP_CALLS);
    int before = usedDirectMemory();
    test:assertTrue(before >= 0, "The default allocator does not report its memory");

    check sendCutOffRequests(path, callNext, BODY_RELEASE_CALLS);

    int growth = usedDirectMemory() - before;
    test:assertTrue(growth < BODY_RELEASE_MAX_GROWTH,
            string `Direct memory grew by ${growth} bytes after ${BODY_RELEASE_CALLS} cut-off requests to ${path}`);
}

function sendCutOffRequests(string path, boolean callNext, int calls) returns error? {
    int expected = bodyReleaseInterceptions(callNext) + calls;
    foreach int i in 0 ..< calls {
        check sendTruncatedRequest(bodyReleaseTestPort, path, BODY_RELEASE_DECLARED_SIZE, BODY_RELEASE_SENT_SIZE);
    }
    int waited = 0;
    while bodyReleaseInterceptions(callNext) < expected && waited < 300 {
        runtime:sleep(0.1);
        waited += 1;
    }
    test:assertEquals(bodyReleaseInterceptions(callNext), expected, "Not every interceptor finished");
    // Lets the resource, or the interceptor's response, finish with the request.
    runtime:sleep(2);
}

function countBodyReleaseInterception(boolean callNext) {
    if callNext {
        lock {
            bodyReleaseNextCount += 1;
        }
    } else {
        lock {
            bodyReleaseRespondCount += 1;
        }
    }
}

function bodyReleaseInterceptions(boolean callNext) returns int {
    if callNext {
        lock {
            return bodyReleaseNextCount;
        }
    }
    lock {
        return bodyReleaseRespondCount;
    }
}

function sendTruncatedRequest(int port, string path, int declaredLength, int sentLength) returns error? = @java:Method {
    'class: "io.ballerina.stdlib.http.testutils.ExternTruncatedRequestTestUtil"
} external;

function usedDirectMemory() returns int = @java:Method {
    'class: "io.ballerina.stdlib.http.testutils.ExternBufferPoolTestUtil"
} external;
