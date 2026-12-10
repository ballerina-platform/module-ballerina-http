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
import ballerina/io;
import ballerina/lang.runtime;
import ballerina/test;

const int DISCARD_WARM_UP_CALLS = 3;
const int DISCARD_CALLS = 20;
// Unreleased, each unread response keeps up to the 2 MB that is queued before reading pauses: about 40 MB.
const int DISCARD_MAX_GROWTH = 16 * 1024 * 1024;
const string ALREADY_RELEASED = "Entity body content is already released";
const int SLOW_BODY_CHUNKS = 32;
const int SLOW_BODY_CHUNK_SIZE = 64 * 1024;

final http:Client discardBodyClient = check new (string `localhost:${discardBodyTestPort}`,
    httpVersion = http:HTTP_1_1);
// One connection, so a call that follows an undrained response has none to use.
final http:Client discardBodySingleConnectionClient = check new (string `localhost:${discardBodyTestPort}`,
    httpVersion = http:HTTP_1_1, poolConfig = {maxActiveConnections: 1, waitTime: 5});
final http:Client discardBodyHttp2Client = check new (string `localhost:${discardBodyHttp2TestPort}`,
    http2Settings = {http2PriorKnowledge: true}, timeout = 5);
final http:Client discardBodyProxyClient = check new (string `localhost:${discardBodyProxyTestPort}`,
    httpVersion = http:HTTP_1_1);

isolated int sseEventsSent = 0;

service /discardBody on new http:Listener(discardBodyTestPort, httpVersion = http:HTTP_1_1) {

    resource function get big() returns http:Response {
        return jsonResponse(fill("", "", "a"));
    }

    resource function get small() returns string {
        return "ok";
    }
}

service /discardBody on new http:Listener(discardBodyHttp2TestPort) {

    resource function get big() returns http:Response {
        return jsonResponse(fill("", "", "a"));
    }

    resource function get small() returns string {
        return "ok";
    }

    // Returns the client's port, which identifies the connection the call came on.
    resource function get port(http:Caller caller) returns error? {
        check caller->respond(caller.remoteAddress.port);
    }

    resource function get events() returns stream<http:SseEvent, error?> {
        return new (new EndlessEvents());
    }

    resource function get slow() returns http:Response {
        http:Response res = new;
        res.setByteStream(new (new SlowBody()));
        return res;
    }
}

service /discardBody on new http:Listener(discardBodyProxyTestPort, httpVersion = http:HTTP_1_1) {

    // Discards the backend response while it is still being forwarded.
    resource function get forward(http:Caller caller) returns error? {
        http:Response res = check discardBodyHttp2Client->get("/discardBody/slow");
        future<error?> forwarding = start caller->respond(res);
        runtime:sleep(1);
        res.discardBody();
        check wait forwarding;
    }
}

isolated class EndlessEvents {
    public isolated function next() returns record {|http:SseEvent value;|}|error? {
        runtime:sleep(0.01);
        lock {
            sseEventsSent += 1;
        }
        return {value: {data: "tick"}};
    }
}

isolated class SlowBody {
    private int remaining = SLOW_BODY_CHUNKS;

    public isolated function next() returns record {|byte[] value;|}|io:Error? {
        lock {
            if self.remaining == 0 {
                return ();
            }
            self.remaining -= 1;
        }
        runtime:sleep(0.1);
        byte[] chunk = [];
        chunk.setLength(SLOW_BODY_CHUNK_SIZE);
        return {value: chunk};
    }
}

@test:Config {groups: ["discardBody"]}
function testDiscardBodyReleasesUnreadHttp1Response() returns error? {
    check callAndDiscard(DISCARD_WARM_UP_CALLS);
    int before = usedDirectMemory();
    test:assertTrue(before >= 0, "The default allocator does not report its memory");

    check callAndDiscard(DISCARD_CALLS);
    // Lets the rest of each body arrive and be released.
    runtime:sleep(2);

    int growth = usedDirectMemory() - before;
    test:assertTrue(growth < DISCARD_MAX_GROWTH,
            string `Direct memory grew by ${growth} bytes after ${DISCARD_CALLS} responses were discarded`);
}

function callAndDiscard(int calls) returns error? {
    foreach int i in 0 ..< calls {
        http:Response response = check discardBodyClient->get("/discardBody/big");
        response.discardBody();
    }
}

@test:Config {groups: ["discardBody"]}
function testReadAfterDiscardBodyFailsAndConnectionIsReused() returns error? {
    http:Response response = check discardBodySingleConnectionClient->get("/discardBody/big");
    response.discardBody();

    assertAlreadyReleased(response.getTextPayload());
    assertAlreadyReleased(response.getJsonPayload());
    assertAlreadyReleased(response.getBinaryPayload());
    // The drained connection is back in the pool of one.
    string body = check discardBodySingleConnectionClient->get("/discardBody/small");
    test:assertEquals(body, "ok");
}

function assertAlreadyReleased(anydata|error payload) {
    if payload !is error {
        test:assertFail("A read after discardBody() must fail");
    }
    error? cause = payload.cause();
    test:assertTrue(cause is error && cause.message() == ALREADY_RELEASED, payload.message());
}

@test:Config {groups: ["discardBody"]}
function testDiscardBodyTwiceDoesNothing() returns error? {
    http:Response response = check discardBodySingleConnectionClient->get("/discardBody/big");
    response.discardBody();
    response.discardBody();

    assertAlreadyReleased(response.getTextPayload());
    string body = check discardBodySingleConnectionClient->get("/discardBody/small");
    test:assertEquals(body, "ok");
}

@test:Config {groups: ["discardBody"]}
function testDiscardBodyAfterReadDoesNothing() returns error? {
    http:Response response = check discardBodySingleConnectionClient->get("/discardBody/small");
    string body = check response.getTextPayload();
    response.discardBody();

    test:assertEquals(check response.getTextPayload(), body);
}

@test:Config {groups: ["discardBody"]}
function testDiscardBodyEndsByteStream() returns error? {
    http:Response response = check discardBodySingleConnectionClient->get("/discardBody/big");
    // Small reads, so the stream still holds part of the chunk it is reading when the body is discarded.
    stream<byte[], io:Error?> body = check response.getByteStream(100);
    record {|byte[] value;|}? first = check body.next();
    test:assertTrue(first is record {|byte[] value;|}, "The body must start before it is discarded");

    response.discardBody();

    test:assertEquals(check body.next(), (), "A discarded body must end its stream");
    string small = check discardBodySingleConnectionClient->get("/discardBody/small");
    test:assertEquals(small, "ok");
}

@test:Config {groups: ["discardBody"]}
function testDiscardBodyOfCreatedResponseDoesNothing() returns error? {
    http:Response empty = new;
    empty.discardBody();
    string|error emptyPayload = empty.getTextPayload();
    test:assertTrue(emptyPayload is http:NoContentError, "A created response without a body must still have none");

    http:Response response = new;
    response.setTextPayload("created");
    response.discardBody();
    test:assertEquals(check response.getTextPayload(), "created");
}

@test:Config {groups: ["discardBody"]}
function testDiscardBodyResetsHttp2Response() returns error? {
    int connection = check discardBodyHttp2Client->get("/discardBody/port");
    http:Response response = check discardBodyHttp2Client->get("/discardBody/big");
    response.discardBody();

    assertAlreadyReleased(response.getTextPayload());
    // At once, on the same connection: the unread body held its whole receive window, and the reset returns it.
    string body = check discardBodyHttp2Client->get("/discardBody/small");
    test:assertEquals(body, "ok");
    int connectionAfterDiscard = check discardBodyHttp2Client->get("/discardBody/port");
    test:assertEquals(connectionAfterDiscard, connection, "The discarded call closed the connection");
}

@test:Config {groups: ["discardBody"]}
function testDiscardBodyEndsEndlessHttp2EventStream() returns error? {
    http:Response response = check discardBodyHttp2Client->get("/discardBody/events");
    stream<http:SseEvent, error?> events = check response.getSseEventStream();
    _ = check events.next();

    response.discardBody();

    test:assertEquals(check events.next(), (), "A discarded body must end its event stream");
    assertEventsStopped();
}

@test:Config {groups: ["discardBody"]}
function testClosingEndlessHttp2EventStreamResetsIt() returns error? {
    http:Response response = check discardBodyHttp2Client->get("/discardBody/events");
    stream<http:SseEvent, error?> events = check response.getSseEventStream();
    _ = check events.next();

    check events.close();

    assertEventsStopped();
}

// The backend keeps sending as long as its stream is open, so a stopped count shows the stream was reset.
function assertEventsStopped() {
    runtime:sleep(1);
    int stoppedAt = eventsSent();
    runtime:sleep(1);
    test:assertEquals(eventsSent(), stoppedAt, "The backend kept sending events after the stream was dropped");
}

isolated function eventsSent() returns int {
    lock {
        return sseEventsSent;
    }
}

@test:Config {groups: ["discardBody"]}
function testDiscardBodyLeavesForwardedBodyAlone() returns error? {
    http:Response response = check discardBodyProxyClient->get("/discardBody/forward");
    byte[] body = check response.getBinaryPayload();
    test:assertEquals(body.length(), SLOW_BODY_CHUNKS * SLOW_BODY_CHUNK_SIZE, "The forwarded body was cut off");
}
