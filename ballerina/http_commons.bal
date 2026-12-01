// Copyright (c) 2018 WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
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

import ballerina/jballerina.java;
import ballerina/lang.value as val;
import ballerina/mime;
import ballerina/io;
import ballerina/observe;
import ballerina/scan;
import ballerina/time;
import ballerina/log;
import ballerina/lang.'string as strings;
import ballerina/url;
import ballerina/data.jsondata;
import ballerina/data.xmldata;

final boolean observabilityEnabled = observe:isObservabilityEnabled();

# Parses the header value which contains multiple values or parameters.
# ```ballerina
#  http:HeaderValue[] values = check http:parseHeader("text/plain;level=1;q=0.6, application/xml;level=2");
# ```
#
# + headerValue - The header value
# + return - An array of `http:HeaderValue` typed record containing the value and its parameter map
#            or else an `http:ClientError` if the header parsing fails
public isolated function parseHeader(string headerValue) returns HeaderValue[]|ClientError = @java:Method {
    'class: "io.ballerina.stdlib.http.api.nativeimpl.ParseHeader",
    name: "parseHeader"
} external;

# Converts the headers represented as a map of `anydata` to a map of `string` or `string` array. The `value:toString`
# method will be used to convert the values to `string`. Additionally if the header name is specified by the
# `http:Header` annotation, then it will be used as the header name.
# ```ballerina
# type Headers record {
#   @http:Header {name: "X-API-VERSION"}
#   string apiVersion;
#   int id;
# };
#
# Headers headers = {apiVersion: "v1", id: 1};
# map<string|string[]> headersMap = http:getHeaderMap(headers); // { "X-API-VERSION": "v1", "id": "1" }
# ```
#
# + headers - The headers represented as a map of anydata
# + return - A map of string or string array representing the headers
public isolated function getHeaderMap(map<anydata> headers) returns map<string|string[]> {
    return map from var [key, value] in headers.entries()
        select [getHeaderName(key, typeof headers), getHeaderValue(value)];
}

# If the query name is specified by the `http:Query` annotation, then this function will return the queries map
# with the specified query name. Otherwise, it will return the map as it is.
# ```ballerina
# type Queries record {
#   @http:Query {name: "filter_ids"}
#   string[] ids;
# };
#
# Queries queries = {ids: ["1", "2"]};
# map<anydata> queriesMap = http:getQueryMap(queries); // { "filter_ids": ["1", "2"] }
# ```
#
# + queries - The queries represented as a map of anydata
# + return - The queries map with names specified by the `http:Query` annotation
public isolated function getQueryMap(map<anydata> queries) returns map<anydata> {
    return map from var [key, value] in queries.entries()
        select [getQueryName(key, typeof queries), value];
}

isolated function getQueryName(string key, typedesc<map<anydata>> queryParamType) returns string = @java:Method {
    'class: "io.ballerina.stdlib.http.api.nativeimpl.ExternUtils",
    name: "getQueryName"
} external;

isolated function getHeaderName(string key, typedesc<map<anydata>> headerParamType) returns string = @java:Method {
    'class: "io.ballerina.stdlib.http.api.nativeimpl.ExternUtils",
    name: "getHeaderName"
} external;

isolated function getHeaderValue(anydata value) returns string|string[] => value is anydata[] ? value.'map(v => v.toString()) : value.toString();

isolated function buildRequest(RequestMessage message, string? mediaType) returns Request|ClientError {
    Request request = new;
    if message is () {
        request.noEntityBody = true;
        return request;
    } else if message is Request {
        request = message;
        request.noEntityBody = !request.checkEntityBodyAvailability();
    } else if message is string {
        request.setTextPayload(message);
    } else if message is xml {
        request.setXmlPayload(message);
    } else if message is byte[] {
        request.setBinaryPayload(message);
    } else if message is stream<byte[], io:Error?> {
        request.setByteStream(message);
    } else if message is mime:Entity[] {
        request.setBodyParts(message);
    } else if message is anydata {
        if message is map<anydata> && isXmlMediaType(mediaType) {
            xml|ClientError payload = processXmlContent(message);
            if payload is ClientError {
                return payload;
            }
            request.setXmlPayload(payload, mediaType);
            return request;
        }
        match mediaType {
            mime:APPLICATION_FORM_URLENCODED => {
                map<string>|error pairs = val:cloneWithType(message);
                if pairs is error {
                    return error InitializingOutboundRequestError("unsupported content for application/x-www-form-urlencoded media type");
                }
                string payload = check processUrlEncodedContent(pairs);
                request.setTextPayload(payload, mime:APPLICATION_FORM_URLENCODED);
            }
            _ => {
                json payload = check processJsonContent(message);
                request.setJsonPayload(payload);
            }
        }
    } else {
        string errorMsg = "invalid request body type. expected one of the types: http:Request|xml|json|table<map<json>>|(map<json>|table<map<json>>)[]|mime:Entity[]|stream<byte[], io:Error?>";
        panic error InitializingOutboundRequestError(errorMsg);
    }
    return request;
}

isolated function processUrlEncodedContent(map<string> message) returns string|ClientError {
    do {
        string[] messageParams = [];
        foreach var ['key, value] in message.entries() {
            string encodedValue = check url:encode(value, "UTF-8");
            string entry = string `${'key}=${encodedValue}`;
            messageParams.push(entry);
        }
        return strings:'join("&", ...messageParams);
    } on fail var e {
        return error InitializingOutboundRequestError("content encoding error: " + e.message(), e);
    }
}

isolated function isXmlMediaType(string? mediaType) returns boolean {
    if mediaType is () {
        return false;
    }
    int? paramIndex = mediaType.indexOf(";");
    string baseType = (paramIndex is int ? mediaType.substring(0, paramIndex) : mediaType).trim().toLowerAscii();
    return XML_PATTERN.isFullMatch(baseType);
}

isolated function processXmlContent(map<anydata> message) returns xml|ClientError {
    xml|error result = trap xmldata:toXml(message);
    if result is error {
        return error InitializingOutboundRequestError("xml conversion error: " + result.message(), result);
    }
    return result;
}

isolated function processJsonContent(anydata message) returns json|ClientError {
    var result = trap jsondata:toJson(message);
    if result is error {
        return error InitializingOutboundRequestError("json conversion error: " + result.message(), result);
    }
    return result;
}

isolated function buildResponse(ResponseMessage message, string? resourceAccessor) returns Response|ListenerError {
    if message is () {
        return new Response();
    }
    if message is Response {
        return message;
    }
    Response response = new;
    if message is string {
        response.setTextPayload(message);
    } else if message is xml {
        response.setXmlPayload(message);
    } else if message is byte[] {
        response.setBinaryPayload(message);
    } else if message is stream<byte[], io:Error?> {
        response.setByteStream(message);
    } else if message is stream<SseEvent, error?> {
        response.setSseEventStream(message);
    } else if message is mime:Entity[] {
        response.setBodyParts(message);
    } else if message is anydata {
        var result = trap jsondata:toJson(message);
        if result is error {
            return error InitializingOutboundResponseError("json conversion error: " + result.message(), result);
        } else {
            response.setJsonPayload(result);
        }
    } else {
        string errorMsg = "invalid response body type. expected one of the types: http:Response|xml|json|table<map<json>>|(map<json>|table<map<json>>)[]|mime:Entity[]|stream<byte[], io:Error?>";
        panic error InitializingOutboundResponseError(errorMsg);
    }
    if resourceAccessor == HTTP_POST {
        response.statusCode = STATUS_CREATED;
    }
    return response;
}

isolated function populateOptions(Request request, string? mediaType, map<string|string[]>? headers) {
    // This method is called after setting the payload. Hence default content type header will be overridden.
    // Update content-type header according to the priority. (Highest to lowest)
    // 1. MediaType arg in client method
    // 2. Headers arg in client method
    // 3. Default content type related to payload
    populateHeaders(request, headers);
    if mediaType is string {
        request.setHeader(CONTENT_TYPE, mediaType);
    }
}

isolated function buildRequestWithHeaders(map<string|string[]>? headers) returns Request {
    Request request = new;
    request.noEntityBody = true;
    populateHeaders(request, headers);
    return request;
}

isolated function populateHeaders(Request request, map<string|string[]>? headers) {
    if headers is () {
        return;
    }

    foreach var [headerKey, headerValue] in getHeaderMap(headers).entries() {
        if headerValue is string[] {
            foreach string value in headerValue {
                request.addHeader(headerKey, value);
            }
        } else {
            request.setHeader(headerKey, headerValue);
        }
    }
}

# The HEAD remote function implementation of the Circuit Breaker. This wraps the `head` function of the underlying
# HTTP remote function provider.

# + path - Resource path
# + outRequest - A Request struct
# + requestAction - `HttpOperation` related to the request
# + httpClient - HTTP client which uses to call the relevant functions
# + verb - HTTP verb used for submit method
# + return - The response for the request or an `http:ClientError` if failed to establish communication with the upstream server
isolated function invokeEndpoint (string path, Request outRequest, HttpOperation requestAction, HttpClient httpClient,
        string verb = "") returns  HttpResponse|ClientError {

    if HTTP_GET == requestAction {
        var result = httpClient->get(path, message = outRequest);
        return result;
    } else if HTTP_POST == requestAction {
        var result = httpClient->post(path, outRequest);
        return result;
    } else if HTTP_OPTIONS == requestAction {
        var result = httpClient->options(path, message = outRequest);
        return result;
    } else if HTTP_PUT == requestAction {
        var result = httpClient->put(path, outRequest);
        return result;
    } else if HTTP_DELETE == requestAction {
        var result = httpClient->delete(path, outRequest);
        return result;
    } else if HTTP_PATCH == requestAction {
        var result = httpClient->patch(path, outRequest);
        return result;
    } else if HTTP_FORWARD == requestAction {
        var result = httpClient->forward(path, outRequest);
        return result;
    } else if HTTP_HEAD == requestAction {
        var result = httpClient->head(path, message = outRequest);
        return result;
    } else if HTTP_SUBMIT == requestAction {
        return httpClient->submit(verb, path, outRequest);
    } else {
        return getError();
    }
}

// Extracts HttpOperation from the Http verb passed in.
isolated function extractHttpOperation (string httpVerb) returns HttpOperation {
    HttpOperation inferredConnectorAction = HTTP_NONE;
    if "GET" == httpVerb {
        inferredConnectorAction = HTTP_GET;
    } else if "POST" == httpVerb {
        inferredConnectorAction = HTTP_POST;
    } else if "OPTIONS" == httpVerb {
        inferredConnectorAction = HTTP_OPTIONS;
    } else if "PUT" == httpVerb {
        inferredConnectorAction = HTTP_PUT;
    } else if "DELETE" == httpVerb {
        inferredConnectorAction = HTTP_DELETE;
    } else if "PATCH" == httpVerb {
        inferredConnectorAction = HTTP_PATCH;
    } else if "FORWARD" == httpVerb {
        inferredConnectorAction = HTTP_FORWARD;
    } else if "HEAD" == httpVerb {
        inferredConnectorAction = HTTP_HEAD;
    } else if "SUBMIT" == httpVerb {
        inferredConnectorAction = HTTP_SUBMIT;
    }
    return inferredConnectorAction;
}

isolated function getError() returns UnsupportedActionError {
    return error UnsupportedActionError("Unsupported connector action received.");
}

isolated function populateRequestFields (Request originalRequest, Request newRequest)  {
    newRequest.rawPath = originalRequest.rawPath;
    newRequest.method = originalRequest.method;
    newRequest.httpVersion = originalRequest.httpVersion;
    newRequest.cacheControl = originalRequest.cacheControl;
    newRequest.userAgent = originalRequest.userAgent;
    newRequest.extraPathInfo = originalRequest.extraPathInfo;
}

// Builds the message of a multipart request. Byte stream parts are read into memory only if `bufferStreams` is set;
// otherwise, they are left to be streamed.
isolated function populateMultipartRequest(Request inRequest, boolean bufferStreams) returns Request|ClientError {
    if isMultipartRequest(inRequest) {
        mime:Entity[] bodyParts = check inRequest.getBodyParts();
        bodyParts = check bufferBodyParts(bodyParts, bufferStreams);
        inRequest.setBodyParts(bodyParts, inRequest.getContentType());
    }
    return inRequest;
}

// Builds the body parts, at all nesting levels, so that they can be sent more than once.
isolated function bufferBodyParts(mime:Entity[] bodyParts, boolean bufferStreams) returns mime:Entity[]|ClientError {
    foreach int partIndex in 0 ..< bodyParts.length() {
        mime:Entity bodyPart = bodyParts[partIndex];
        if isNestedEntity(bodyPart) {
            mime:Entity[]|error nestedParts = bodyPart.getBodyParts();
            if nestedParts is error {
                return error GenericClientError(nestedParts.message(), nestedParts);
            }
            mime:Entity[] childParts = check bufferBodyParts(nestedParts, bufferStreams);
            bodyPart.setBodyParts(childParts, bodyPart.getContentType());
        } else {
            if !bufferStreams && isByteStreamEntity(bodyPart) {
                continue;
            }
            bodyPart = check bufferBodyPartByteStream(bodyPart);
            bodyParts[partIndex] = bodyPart;
            // When performing passthrough scenarios, message needs to be built before
            // invoking the endpoint to create a message datasource.
            byte[]|error bodyPartBlobContent = bodyPart.getByteArray();
            if bodyPartBlobContent is error {
                log:printDebug("Error building datasource for multipart request: " + bodyPartBlobContent.message());
            }
        }
    }
    return bodyParts;
}

isolated function isByteStreamEntity(mime:Entity entity) returns boolean {
    return externGetMimeByteStream(entity) is stream<byte[], io:Error?>;
}

// Reads the entity's byte stream body into memory. Returns nil if the body is not a stream, or the stream's error.
isolated function readEntityByteStream(mime:Entity entity) returns byte[]|ClientError? {
    stream<byte[], io:Error?>|mime:Error? byteStream = externGetMimeByteStream(entity);
    if byteStream is () || byteStream is mime:Error {
        return;
    }
    byte[] content = [];
    error? result = from byte[] chunk in byteStream
        do {
            content.push(...chunk);
        };
    // The stream is not used again, so release its resources whether or not it was read fully.
    error? closeResult = byteStream.close();
    if result is error {
        return error GenericClientError("Error reading the byte stream of the payload: " + result.message(), result);
    }
    if closeResult is error {
        // The whole stream is already in memory, so a failure to release it does not stop the request from being sent.
        log:printDebug("Error closing the byte stream of the payload: " + closeResult.message());
    }
    return content;
}

// Returns a body part with the stream content held in memory, so it can be sent again. A new entity is needed because
// the drained stream stays attached to the original. Parts that are not streams are returned as they are.
// The whole stream is held in memory; there is no size limit (ballerina-library#9652).
isolated function bufferBodyPartByteStream(mime:Entity bodyPart) returns mime:Entity|ClientError {
    byte[]? content = check readEntityByteStream(bodyPart);
    if content is () {
        return bodyPart;
    }
    mime:Entity bufferedPart = new;
    foreach string headerName in bodyPart.getHeaderNames() {
        string[]|mime:HeaderNotFoundError headerValues = bodyPart.getHeaders(headerName);
        if headerValues is string[] {
            foreach string headerValue in headerValues {
                bufferedPart.addHeader(headerName, headerValue);
            }
        }
    }
    setByteArray(bufferedPart, content, bodyPart.getContentType(), ());
    return bufferedPart;
}

// Builds the payload of a non-multipart request so that it can be sent more than once. A byte stream is read into
// memory (once) only if `bufferStreams` is set; otherwise, it is left to be streamed. The whole stream is held in
// memory; there is no size limit (ballerina-library#9652).
isolated function bufferRequestPayloadForResend(Request request, boolean bufferStreams) returns ClientError? {
    if isMultipartRequest(request) {
        return;
    }
    if request.hasMsgDataSource() {
        // Already built, possibly by an outer client; the entity may still hold the drained stream.
        return;
    }
    mime:Entity entity = check request.getEntityWithBodyAndWithoutHeaders();
    if isByteStreamEntity(entity) {
        if bufferStreams {
            byte[]? streamContent = check readEntityByteStream(entity);
            if streamContent is byte[] {
                request.setBinaryPayload(streamContent);
            }
        }
        return;
    }
    byte[]|error binaryPayload = externGetByteArray(entity);
    if binaryPayload is error {
        log:printDebug("Error building payload for request resend: " + binaryPayload.message());
    }
}

// Prepares a request of any kind so that it can be sent more than once. Byte streams are read into memory only if
// `bufferStreams` is set; otherwise, they are left to be streamed.
isolated function prepareRequestForResend(Request request, boolean bufferStreams) returns Request|ClientError {
    if isMultipartRequest(request) {
        return populateMultipartRequest(request, bufferStreams);
    }
    check bufferRequestPayloadForResend(request, bufferStreams);
    return request;
}

isolated function isMultipartRequest(Request request) returns boolean {
    return request.hasHeader(mime:CONTENT_TYPE) &&
        request.getContentType().startsWith(MULTIPART_AS_PRIMARY_TYPE);
}

isolated function isNestedEntity(mime:Entity entity) returns boolean {
    return entity.hasHeader(mime:CONTENT_TYPE) &&
        entity.getContentType().startsWith(MULTIPART_AS_PRIMARY_TYPE);
}

isolated function createFailoverRequest(Request request, mime:Entity requestEntity) returns Request|ClientError {
    if isMultipartRequest(request) {
        return populateMultipartRequest(request, true);
    } else {
        Request newOutRequest = new;
        populateRequestFields(request, newOutRequest);
        newOutRequest.setEntity(requestEntity);
        newOutRequest.noEntityBody = request.noEntityBody;
        copyHostHeaderFlag(request, newOutRequest);
        return newOutRequest;
    }
}

// Keeps a `Host` header set by the caller from being overwritten with the host of the target.
isolated function copyHostHeaderFlag(Request originalRequest, Request newRequest) = @java:Method {
    'class: "io.ballerina.stdlib.http.api.nativeimpl.ExternHeaders"
} external;

isolated function getInvalidTypeError() returns ClientError {
    return error GenericClientError("Invalid return type found for the HTTP operation");
}

isolated function createErrorForNoPayload(mime:Error err) returns ClientError {
    return error NoContentError("No content", err);
}

// The messages that the call's total timeout and a cancel by the caller fail a body that is still being read with
const string CALL_TIMEOUT_EXCEEDED_MESSAGE = "Call timeout exceeded: the call did not complete within ";
const string CALL_CANCELLED_MESSAGE = "Call cancelled by the caller";

// The error of a body that could not be read. A body that failed because its call ran out of time, or was cancelled,
// fails with the error of that, which is distinct from the idle timeout, and not with a generic one.
isolated function createBodyReadError(string message, error cause) returns ClientError {
    CallTimeoutError|CallCancelledError? callAbortError = findCallAbortError(cause);
    if callAbortError is error {
        return callAbortError;
    }
    return error GenericClientError(message, cause);
}

// Finds the failure of a call that ran out of time, or was cancelled, in the chain of causes of an error.
isolated function findCallAbortError(error err) returns CallTimeoutError|CallCancelledError? {
    error? current = err;
    while current is error {
        if current is CallTimeoutError|CallCancelledError {
            return current;
        }
        string message = current.message();
        int? timeoutAt = message.indexOf(CALL_TIMEOUT_EXCEEDED_MESSAGE);
        if timeoutAt is int {
            return error CallTimeoutError(message.substring(timeoutAt), err);
        }
        if message.endsWith(CALL_CANCELLED_MESSAGE) {
            return error CallCancelledError(CALL_CANCELLED_MESSAGE, err);
        }
        current = current.cause();
    }
    return;
}

isolated function getStatusCodeRange(string statusCode) returns string {
    return statusCode.substring(0, 1) + STATUS_CODE_GROUP_SUFFIX;
}

# Returns a random UUID string.
#
# + return - The random string
isolated function uuid() returns string {
    var result = java:toString(nativeUuid());
    if result is string {
        return result;
    } else {
        panic error("Error occured when converting the UUID to string.");
    }
}

# Add observability information as tags
#
# + path - Resource path
# + method - http method of the request
# + statusCode - status code of the response
# + url - The request URL
@scan:Suppress {rules: [scan:CHECKPANIC_USAGE], reason: "observe:addTagToSpan with the default span ID and observe:addTagToMetrics never return an error"}
isolated function addObservabilityInformation(string path, string method, int statusCode, string url) {
    string statusCodeConverted = statusCode.toString();
    _ = checkpanic observe:addTagToSpan(HTTP_URL, path);
    _ = checkpanic observe:addTagToSpan(HTTP_METHOD, method);
    _ = checkpanic observe:addTagToSpan(HTTP_STATUS_CODE, statusCodeConverted);
    _ = checkpanic observe:addTagToSpan(HTTP_BASE_URL, url);

    _ = checkpanic observe:addTagToMetrics(HTTP_METHOD, method);
    _ = checkpanic observe:addTagToMetrics(HTTP_BASE_URL, url);
    _ = checkpanic observe:addTagToMetrics(HTTP_STATUS_CODE_GROUP, getStatusCodeRange(statusCodeConverted));
}

//Resolve a given path against a given URI.
isolated function resolve(string baseUrl, string path) returns string|ClientError = @java:Method {
    'class: "io.ballerina.stdlib.http.uri.nativeimpl.Resolve",
    name: "resolve"
} external;

//Returns a random UUID string.
isolated function nativeUuid() returns handle = @java:Method {
    name: "randomUUID",
    'class: "java.util.UUID"
} external;

// Non-blocking payload retrieval common external isolated functions
isolated function externGetJson(mime:Entity entity) returns json|mime:ParserError = @java:Method {
    'class: "io.ballerina.stdlib.http.api.nativeimpl.ExternHttpDataSourceBuilder",
    name: "getNonBlockingJson"
} external;

isolated function externGetXml(mime:Entity entity) returns xml|mime:ParserError = @java:Method {
    'class: "io.ballerina.stdlib.http.api.nativeimpl.ExternHttpDataSourceBuilder",
    name: "getNonBlockingXml"
} external;

isolated function externGetText(mime:Entity entity) returns string|mime:ParserError = @java:Method {
    'class: "io.ballerina.stdlib.http.api.nativeimpl.ExternHttpDataSourceBuilder",
    name: "getNonBlockingText"
} external;

isolated function externGetByteArray(mime:Entity entity) returns byte[]|mime:ParserError = @java:Method {
    'class: "io.ballerina.stdlib.http.api.nativeimpl.ExternHttpDataSourceBuilder",
    name: "getNonBlockingByteArray"
} external;

isolated function externGetByteChannel(mime:Entity entity) returns io:ReadableByteChannel|mime:ParserError =
@java:Method {
    'class: "io.ballerina.stdlib.http.api.nativeimpl.ExternHttpDataSourceBuilder",
    name: "getByteChannel"
} external;

isolated function externPopulateInputStream(mime:Entity entity) = @java:Method {
    'class: "io.ballerina.stdlib.http.api.nativeimpl.ExternHttpDataSourceBuilder",
    name: "populateInputStream"
} external;

isolated function getEntityByteStream(mime:Entity entity, int arraySize) returns stream<byte[], io:Error?>|mime:Error {
    if arraySize <= 0 {
        return error mime:GenericMimeError(string `The array size of a byte stream must be positive, but was ${arraySize}`);
    }
    externPopulateInputStream(entity);
    return entity.getByteStream(arraySize);
}

const int AVAILABLE_BYTES_ARRAY_SIZE = 8192;

// Unlike getEntityByteStream, whose arrays are filled to the array size, each array holds the bytes already
// received, so a streamed body such as an event stream is handed on as it arrives.
isolated function getEntityAvailableByteStream(mime:Entity entity) returns stream<byte[], io:Error?>|mime:Error {
    externPopulateInputStream(entity);
    stream<byte[], io:Error?>|mime:Error? byteStream = externGetMimeByteStream(entity);
    if byteStream is () {
        return new stream<byte[], io:Error?>(new EntityByteStream(entity, AVAILABLE_BYTES_ARRAY_SIZE));
    }
    return byteStream;
}

class EntityByteStream {
    private final mime:Entity entity;
    private final int arraySize;
    private boolean isClosed = false;

    isolated function init(mime:Entity entity, int arraySize) {
        self.entity = entity;
        self.arraySize = arraySize;
    }

    public isolated function next() returns record {|byte[] value;|}|io:Error? {
        byte[]|io:Error? bytes = externReadByteStreamEntry(self.entity, self.arraySize);
        return bytes is byte[] ? {value: bytes} : bytes;
    }

    public isolated function close() returns io:Error? {
        if !self.isClosed {
            // Closed even if closing fails, as the channel cannot be read or closed again after a failed close
            self.isClosed = true;
            check externCloseByteStream(self.entity);
        }
    }
}

// Gives a byte stream already set on the entity, an error if the body cannot be streamed, or nil when the body
// is read through the entity's byte channel.
isolated function externGetMimeByteStream(mime:Entity entity) returns stream<byte[], io:Error?>|mime:Error? =
@java:Method {
    'class: "io.ballerina.stdlib.mime.nativeimpl.MimeEntityBody",
    name: "getByteStream"
} external;

isolated function externReadByteStreamEntry(mime:Entity entity, int arraySize) returns byte[]|io:Error? =
@java:Method {
    'class: "io.ballerina.stdlib.http.api.nativeimpl.ExternHttpDataSourceBuilder",
    name: "readByteStreamEntry"
} external;

isolated function externCloseByteStream(mime:Entity entity) returns io:Error? = @java:Method {
    'class: "io.ballerina.stdlib.http.api.nativeimpl.ExternHttpDataSourceBuilder",
    name: "closeByteStream"
} external;

// Returns utc value from a given string and pattern.
isolated function utcFromString(string input, string pattern) returns time:Utc|error = @java:Method {
    'class: "io.ballerina.stdlib.http.api.nativeimpl.ExternFormatter"
} external;

// Returns the formatted string from a given utc value and pattern.
isolated function utcToString(time:Utc utc, string pattern) returns string|error = @java:Method {
    'class: "io.ballerina.stdlib.http.api.nativeimpl.ExternFormatter"
} external;

// Overrides the Entity object content-type by newContentType. If `newContentType` is not provided and
// `existingContentType` is not set, then the content-type will be set to default : `application/json`
isolated function setJson(mime:Entity entity, json payload, string existingContentType, string? newContentType) {
    if newContentType is string {
        entity.setJson(payload, newContentType);
    } else {
        if existingContentType == "" {
            entity.setJson(payload);
        } else {
            entity.setJson(payload, existingContentType);
        }
    }
}

// Overrides the Entity object content-type by newContentType. If `newContentType` is not provided and
// `existingContentType` is not set, then the content-type will be set to default : `application/xml`
isolated function setXml(mime:Entity entity, xml payload, string existingContentType, string? newContentType) {
    if newContentType is string {
        entity.setXml(payload, newContentType);
    } else {
        if existingContentType == "" {
            entity.setXml(payload);
        } else {
            entity.setXml(payload, existingContentType);
        }
    }
}

// Overrides the Entity object content-type by newContentType. If `newContentType` is not provided and
// `existingContentType` is not set, then the content-type will be set to default : `text/plain`
isolated function setText(mime:Entity entity, string payload, string existingContentType, string? newContentType) {
    if newContentType is string {
        entity.setText(payload, newContentType);
    } else {
        if existingContentType == "" {
            entity.setText(payload);
        } else {
            entity.setText(payload, existingContentType);
        }
    }
}

// Overrides the Entity object content-type by newContentType. If `newContentType` is not provided and
// `existingContentType` is not set, then the content-type will be set to default : `application/octet-stream`
isolated function setByteArray(mime:Entity entity, byte[] payload, string existingContentType, string? newContentType) {
    if newContentType is string {
        entity.setByteArray(payload, newContentType);
    } else {
        if existingContentType == "" {
            entity.setByteArray(payload);
        } else {
            entity.setByteArray(payload, existingContentType);
        }
    }
}

// Overrides the Entity object content-type by newContentType. If `newContentType` is not provided and
// `existingContentType` is not set, then the content-type will be set to default : `multipart/form-data`
isolated function setBodyParts(mime:Entity entity, mime:Entity[] bodyParts, string existingContentType,
        string? newContentType) {
    if newContentType is string {
        entity.setBodyParts(bodyParts, newContentType);
    } else {
        if existingContentType == "" {
            entity.setBodyParts(bodyParts);
        } else {
            entity.setBodyParts(bodyParts, existingContentType);
        }
    }
}

// Overrides the Entity object content-type by newContentType. If `newContentType` is not provided and
// `existingContentType` is not set, then the content-type will be set to default : `application/octet-stream`
isolated function setFile(mime:Entity entity, string filePath, string existingContentType, string? newContentType) {
    if newContentType is string {
        entity.setFileAsEntityBody(filePath, newContentType);
    } else {
        if existingContentType == "" {
            entity.setFileAsEntityBody(filePath);
        } else {
            entity.setFileAsEntityBody(filePath, existingContentType);
        }
    }
}

// Overrides the Entity object content-type by newContentType. If `newContentType` is not provided and
// `existingContentType` is not set, then the content-type will be set to default : `application/octet-stream`
isolated function setByteStream(mime:Entity entity, stream<byte[], io:Error?> byteStream, string existingContentType,
        string? newContentType) {
    if newContentType is string {
        entity.setByteStream(byteStream, newContentType);
    } else {
        if existingContentType == "" {
            entity.setByteStream(byteStream);
        } else {
            entity.setByteStream(byteStream, existingContentType);
        }
    }
}

isolated function getFormDataMap(string formData) returns map<string>|ClientError {
    map<string> parameters = {};
    if formData == "" {
        return parameters;
    }
    var decodedValue = decode(formData);
    if decodedValue is error {
        return error ClientError("form data decode failure");
    }
    if strings:indexOf(decodedValue, "=") is () {
        return error ClientError("Datasource does not contain form data");
    }
    string[] entries = re`&`.split(decodedValue);
    foreach string entry in entries {
        int? index = entry.indexOf("=");
        if index is int && index != -1 {
            string name = entry.substring(0, index);
            name = name.trim();
            string value = entry.substring(index + 1);
            value = value.trim();
            parameters[name] = value;
        }
    }
    return parameters;
}

# Defines the path parameter types.
public type PathParamType boolean|int|float|decimal|string;

# Defines the possible simple query parameter types.
public type SimpleQueryParamType boolean|int|float|decimal|string;

# Defines the query parameter type supported with client resource methods.
public type QueryParamType SimpleQueryParamType[]|SimpleQueryParamType;

# Defines the record type of query parameters supported with client resource methods.
# + headers - headers which cannot be used as a query field
# + targetType - targetType which cannot be used as a query field
# + message - message which cannot be used as a query field
# + mediaType - mediaType which cannot be used as a query field
public type QueryParams record {|
    never headers?;
    never targetType?;
    never message?;
    never mediaType?;
    QueryParamType...;
|};
