// Copyright (c) 2020 WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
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

import ballerina/log;
import ballerina/mime;
import ballerina/time;

isolated function isNoCacheSet(RequestCacheControl? reqCC, ResponseCacheControl? resCC) returns boolean {
    if reqCC is RequestCacheControl && reqCC.noCache {
        return true;
    }
    if resCC is ResponseCacheControl && resCC.noCache {
        return true;
    }
    return false;
}

isolated function updateResponseTimestamps(Response response, time:Utc requestedTime, time:Utc receivedTime) {
    response.requestTime = requestedTime;
    response.receivedTime = receivedTime;
}

isolated function setAgeHeader(Response cachedResponse) {
    cachedResponse.setHeader(AGE, calculateCurrentResponseAge(cachedResponse).toString());
}

// Based on https://tools.ietf.org/html/rfc7234#section-4.3.4
isolated function updateResponse(Response cachedResponse, Response validationResponse) {
    // 1 - delete warning headers with warn codes 1xx
    // 2 - retain warning headers with warn codes 2xx
    // 3 - use other headers in validation response to replace corresponding headers in cached response
    retain2xxWarnings(cachedResponse);
    replaceHeaders(cachedResponse, validationResponse);
    ResponseCacheControl? validationCacheControl = validationResponse.cacheControl;
    if validationCacheControl is ResponseCacheControl {
        cachedResponse.cacheControl = copyResponseCacheControl(validationCacheControl);
    }
}

isolated function retain2xxWarnings(Response cachedResponse) {
    string[]|error warningHeaders = cachedResponse.getHeaders(WARNING);
    if warningHeaders is string[] {
        cachedResponse.removeHeader(WARNING);
        // TODO: Need to handle this in a better way using regex when the required regex APIs are there
        foreach var warningHeader in warningHeaders {
            if warningHeader.indexOf("214") is int || warningHeader.indexOf("299") is int {
                log:printDebug("Adding warning header: " + warningHeader);
                cachedResponse.addHeader(WARNING, warningHeader);
                continue;
            }
        }
    }
}

// Based on https://tools.ietf.org/html/rfc7234#section-4.3.4
isolated function replaceHeaders(Response cachedResponse, Response validationResponse) {
    string[] headerNames = validationResponse.getHeaderNames();

    log:printDebug("Updating response headers using validation response.");

    foreach var headerName in headerNames {
        cachedResponse.removeHeader(headerName);
        string[]|error headerValues = validationResponse.getHeaders(headerName);
        if headerValues is string[] {
            foreach var value in headerValues {
                cachedResponse.addHeader(headerName, value);
            }
        }
    }
}

type ResponsePayload byte[]|mime:Entity[];

isolated function readPayload(Response response) returns ResponsePayload|ClientError {
    if response.getContentType().startsWith(MULTIPART_AS_PRIMARY_TYPE) {
        return response.getBodyParts();
    }
    return response.getBinaryPayload();
}

isolated function copyPayload(ResponsePayload payload) returns ResponsePayload {
    return payload is mime:Entity[] ? copyBodyParts(payload) : (<byte[]>payload).clone();
}

isolated function copyBodyParts(mime:Entity[] bodyParts) returns mime:Entity[] {
    mime:Entity[] copies = [];
    foreach mime:Entity bodyPart in bodyParts {
        mime:Entity copy = new;
        string contentType = bodyPart.getContentType();
        if contentType.startsWith(MULTIPART_AS_PRIMARY_TYPE) {
            mime:Entity[]|mime:ParserError nestedParts = bodyPart.getBodyParts();
            copy.setBodyParts(nestedParts is mime:Entity[] ? copyBodyParts(nestedParts) : [], contentType);
        } else {
            byte[]|mime:ParserError content = bodyPart.getByteArray();
            copy.setByteArray(content is byte[] ? content.clone() : []);
        }
        copy.removeAllHeaders();
        foreach string headerName in bodyPart.getHeaderNames() {
            string[]|mime:HeaderNotFoundError headerValues = bodyPart.getHeaders(headerName);
            if headerValues is string[] {
                foreach string headerValue in headerValues {
                    copy.addHeader(headerName, headerValue);
                }
            }
        }
        copies.push(copy);
    }
    return copies;
}

isolated function copyResponseWithoutPayload(Response response) returns Response {
    Response copy = new;
    copy.statusCode = response.statusCode;
    copy.reasonPhrase = response.reasonPhrase;
    copy.server = response.server;
    copy.resolvedRequestedURI = response.resolvedRequestedURI;
    copy.cacheControl = copyResponseCacheControl(response.cacheControl);
    copy.requestTime = response.requestTime;
    copy.receivedTime = response.receivedTime;
    copyHeaders(response, copy, LEADING);
    copyHeaders(response, copy, TRAILING);
    return copy;
}

// Setting the payload also sets the Content-Type header, so the copied Content-Type is restored afterwards.
isolated function setCachedPayload(Response response, ResponsePayload payload) {
    string[]|HeaderNotFoundError contentType = response.getHeaders(CONTENT_TYPE);
    if payload is mime:Entity[] {
        response.setBodyParts(payload, contentType is string[] ? contentType[0] : ());
    } else {
        response.setBinaryPayload(<byte[]>payload);
    }
    response.removeHeader(CONTENT_TYPE);
    if contentType is string[] {
        foreach string value in contentType {
            response.addHeader(CONTENT_TYPE, value);
        }
    }
}

isolated function copyHeaders(Response original, Response copy, HeaderPosition position) {
    copy.removeAllHeaders(position);
    foreach string headerName in original.getHeaderNames(position) {
        string[]|HeaderNotFoundError headerValues = original.getHeaders(headerName, position);
        if headerValues is string[] {
            foreach string headerValue in headerValues {
                copy.addHeader(headerName, headerValue, position);
            }
        }
    }
}

isolated function copyResponseCacheControl(ResponseCacheControl? cacheControl) returns ResponseCacheControl? {
    if cacheControl is () {
        return ();
    }
    ResponseCacheControl copy = new;
    copy.mustRevalidate = cacheControl.mustRevalidate;
    copy.noCache = cacheControl.noCache;
    copy.noStore = cacheControl.noStore;
    copy.noTransform = cacheControl.noTransform;
    copy.isPrivate = cacheControl.isPrivate;
    copy.proxyRevalidate = cacheControl.proxyRevalidate;
    copy.maxAge = cacheControl.maxAge;
    copy.sMaxAge = cacheControl.sMaxAge;
    copy.noCacheFields = cacheControl.noCacheFields.clone();
    copy.privateFields = cacheControl.privateFields.clone();
    return copy;
}
