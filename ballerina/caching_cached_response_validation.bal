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
import ballerina/scan;
import ballerina/time;

isolated function getValidationResponse(HttpClient httpClient, Request req, CacheHit cacheHit, HttpCache cache,
                               time:Utc currentT, string path, string httpMethod, boolean isFreshResponse)
                                                                                returns Response|ClientError {
    Response cachedResponse = cacheHit.response;
    // If the no-cache directive is set, always validate the response before serving
    if isFreshResponse {
        log:printDebug("Sending validation request for a fresh response");
    } else {
        log:printDebug("Sending validation request for a stale response");
    }

    var validationResponse = sendValidationRequest(httpClient, httpMethod, path, req, cachedResponse);

    if validationResponse is ClientError {
        // Based on https://tools.ietf.org/html/rfc7234#section-4.2.4, a cache that cannot reach the origin server
        // may serve a stale response unless a directive prohibits it. A fresh response is validated here only
        // because of no-cache, which does not allow serving it without a successful validation.
        if isFreshResponse || req.hasHeader(PRAGMA) || isServingStaleProhibitedInRequestCC(req.cacheControl) ||
                isServingStaleProhibitedInResponseCC(cachedResponse.cacheControl) {
            log:printDebug("Cannot reach origin server, and the cached response cannot be served without validation");
            return validationResponse;
        }
        cachedResponse.setHeader(WARNING, WARNING_111_REVALIDATION_FAILED);
        log:printDebug("Cannot reach origin server. Serving a stale response");
        return cachedResponse;
    }

    log:printDebug("Response for validation request received");

    // Based on https://tools.ietf.org/html/rfc7234#section-4.3.3
    if validationResponse.statusCode == STATUS_NOT_MODIFIED {
        return handle304Response(validationResponse, cacheHit, cache, req.cacheControl, path, httpMethod);
    } else if validationResponse.statusCode >= 500 && validationResponse.statusCode < 600 {
        // May forward the response or act as if the origin server failed to respond and serve a
        // stored response
        // TODO: Make the above mentioned behaviour user-configurable
        return validationResponse;
    } else {
        // Forward the received response and replace the stored responses
        validationResponse.requestTime = currentT;
        cache.put(getCacheKey(httpMethod, path), req.cacheControl, validationResponse);
        log:printDebug("Received a full response. Storing it in cache and forwarding to the client");
        return validationResponse;
    }
}

// Based https://tools.ietf.org/html/rfc7234#section-4.3.1
@scan:Suppress {rules: [scan:CHECKPANIC_USAGE], reason: "Each header is read only after hasHeader confirms it is present"}
isolated function sendValidationRequest(HttpClient httpClient, string httpMethod, string path, Request originalRequest,
        Response cachedResponse) returns Response|ClientError {
    // Set the precondition headers only if the user hasn't explicitly set them.
    boolean userProvidedINMHeader = originalRequest.hasHeader(IF_NONE_MATCH);
    if !userProvidedINMHeader && cachedResponse.hasHeader(ETAG) {
        originalRequest.setHeader(IF_NONE_MATCH, checkpanic cachedResponse.getHeader(ETAG));
    }

    boolean userProvidedIMSHeader = originalRequest.hasHeader(IF_MODIFIED_SINCE);
    if !userProvidedIMSHeader && cachedResponse.hasHeader(LAST_MODIFIED) {
        originalRequest.setHeader(IF_MODIFIED_SINCE, checkpanic cachedResponse.getHeader(LAST_MODIFIED));
    }

    // TODO: handle cases where neither of the above 2 headers are present

    var resp = httpClient->execute(httpMethod, path, originalRequest);

    // Have to remove the precondition headers from the request if they weren't user provided.
    if !userProvidedINMHeader {
        originalRequest.removeHeader(IF_NONE_MATCH);
    }

    if !userProvidedIMSHeader {
        originalRequest.removeHeader(IF_MODIFIED_SINCE);
    }
    return resp;
}

// Based on https://tools.ietf.org/html/rfc7234#section-4.3.4
isolated function handle304Response(Response validationResponse, CacheHit cacheHit, HttpCache cache,
                           RequestCacheControl? requestCacheControl, string path, string httpMethod)
                           returns Response|ClientError {
    Response cachedResponse = cacheHit.response;
    // The Age set at the cache hit is outdated once the response is validated, so it is computed again afterwards.
    cachedResponse.removeHeader(AGE);
    string key = getCacheKey(httpMethod, path);
    // A 304 whose directives prohibit storing the response, such as no-store, removes the stored response instead of
    // updating it, as `put` would not have stored it.
    boolean storable = !cache.isNonCacheableResponse(requestCacheControl, validationResponse.cacheControl);
    if !storable {
        cache.remove(key);
    }
    string|error etag = validationResponse.getHeader(ETAG);
    if etag is string {
        if isAStrongValidator(etag) {
            // Assuming ETags are the only strong validators
            if storable {
                cache.updateByETag(key, etag, false, validationResponse);
            }
            if matchesETag(cachedResponse, etag, false) {
                updateResponse(cachedResponse, validationResponse);
            }
            log:printDebug("304 response received, with a strong validator. Response(s) updated");
            return cachedResponse;
        } else if hasAWeakValidator(validationResponse, etag) {
            // The weak validator should be either an ETag or a last modified date. Precedence given to ETag
            if storable {
                cache.updateByETag(key, etag, true, validationResponse);
            }
            if matchesETag(cachedResponse, etag, true) {
                updateResponse(cachedResponse, validationResponse);
            }
            log:printDebug("304 response received, with a weak validator. Response(s) updated");
            return cachedResponse;
        }
    }

    // Not checking the ETag in validation since it's already checked above.
    // TODO: Need to check whether cachedResponse is the only matching response
    if !cachedResponse.hasHeader(ETAG) && !cachedResponse.hasHeader(LAST_MODIFIED) &&
                                                        !validationResponse.hasHeader(LAST_MODIFIED) {
        log:printDebug("304 response received and stored response do not have validators. Updating the stored response.");
        if storable {
            cache.updateWithoutValidators(key, cacheHit.stored, validationResponse);
        }
        updateResponse(cachedResponse, validationResponse);
    }

    log:printDebug("304 response received, but stored responses were not updated.");
    // TODO: Check if this behaviour is the expected one
    return cachedResponse;
}

// Based on https://tools.ietf.org/html/rfc7234#section-4.3.4
isolated function hasAWeakValidator(Response validationResponse, string etag) returns boolean {
    return (validationResponse.hasHeader(LAST_MODIFIED) || !isAStrongValidator(etag));
}

// Based on https://tools.ietf.org/html/rfc7234#section-4.3.4
isolated function isAStrongValidator(string etag) returns boolean {
    // TODO: Consider cases where Last-Modified can also be treated as a strong validator as per
    // https://tools.ietf.org/html/rfc7232#section-2.2.2
    return !etag.startsWith(WEAK_VALIDATOR_TAG);
}
