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

isolated function copyResponse(Response response) returns Response {
    Response copy = new;
    copy.statusCode = response.statusCode;
    copy.reasonPhrase = response.reasonPhrase;
    copy.server = response.server;
    copy.resolvedRequestedURI = response.resolvedRequestedURI;
    copy.cacheControl = copyResponseCacheControl(response.cacheControl);
    copy.requestTime = response.requestTime;
    copy.receivedTime = response.receivedTime;
    byte[]|ClientError payload = response.getBinaryPayload();
    if payload is byte[] {
        copy.setBinaryPayload(payload.clone());
    }
    // Copied after the payload, which sets a default Content-Type when the response has none.
    copyHeaders(response, copy, LEADING);
    copyHeaders(response, copy, TRAILING);
    return copy;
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
