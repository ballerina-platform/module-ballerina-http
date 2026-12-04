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

import ballerina/cache;
import ballerina/log;

# A stored response: its status, headers and cache metadata, which `HttpCache` changes only under its lock, and its
# payload, which is never changed after it is stored.
type CacheEntry record {|
    Response response;
    StoredPayload payload;
|};

# A cache hit: the caller's copy, and the stored response it was copied from, which only `HttpCache` reads or changes.
type CacheHit record {|
    Response response;
    Response stored;
|};

# Implements a cache for storing HTTP responses. This cache complies with the caching policy set when configuring
# HTTP caching in the HTTP client endpoint.
#
# + cache - The underlying cache used for storing HTTP responses, which holds one response per key
# + policy - Gives the user some control over the caching behaviour. By default, this is set to
#            `CACHE_CONTROL_AND_VALIDATORS`. The default behaviour is to allow caching only when the `cache-control`
#            header and either the `etag` or `last-modified` header are present.
# + isShared - Specifies whether the HTTP caching layer should behave as a public cache or a private cache
public isolated class HttpCache {

    private final cache:Cache cache;
    private final CachingPolicy policy;
    private final boolean isShared;

    # Creates the HTTP cache.
    #
    # + cacheConfig - The configurations for the HTTP cache
    public isolated function init(CacheConfig cacheConfig) {
        cache:CacheConfig config = {
            capacity: cacheConfig.capacity,
            evictionFactor: cacheConfig.evictionFactor
        };
        self.cache = new cache:Cache(config);
        self.policy = cacheConfig.policy;
        self.isShared = cacheConfig.isShared;
    }

    isolated function isAllowedToCache(Response response) returns boolean {
        if self.policy == CACHE_CONTROL_AND_VALIDATORS {
            return response.hasHeader(CACHE_CONTROL) && (response.hasHeader(ETAG) || response.hasHeader(LAST_MODIFIED));
        }

        return true;
    }

    isolated function put(string key, RequestCacheControl? requestCacheControl, Response inboundResponse) {
        if self.isNonCacheableResponse(requestCacheControl, inboundResponse.cacheControl) {
            return;
        }

        if self.isCacheableResponse(inboundResponse) {
            // IMPT: Reading the payload builds it from the stream. If this is not done, the stream will be read by the
            // client and the response will be empty after the first cache hit.
            ResponsePayload|ClientError payload = readPayload(inboundResponse);
            if payload is ClientError {
                log:printDebug("Not caching the response for: " + key + ", as its payload could not be read: " +
                        payload.message());
                return;
            }
            log:printDebug("Adding new cache entry for: " + key);
            Response storedResponse = copyResponseWithoutPayload(inboundResponse);
            // Based on https://tools.ietf.org/html/rfc7231#section-7.1.1.2, a response cached without a Date header
            // gets the time it was received.
            _ = getDateValue(storedResponse);
            CacheEntry entry = {response: storedResponse, payload: toStoredPayload(payload)};
            lock {
                storeEntry(self.cache, key, entry);
            }
        }
    }

    // TODO: Need to consider https://tools.ietf.org/html/rfc7234#section-3.2 as well here
    isolated function isNonCacheableResponse(RequestCacheControl? reqCC, ResponseCacheControl? resCC) returns boolean {
        if resCC is ResponseCacheControl {
            if resCC.noStore || (self.isShared && resCC.isPrivate) {
                return true;
            }
        }

        return (reqCC is RequestCacheControl) && reqCC.noStore;
    }

    // Based on https://tools.ietf.org/html/rfc7234#page-6
    // TODO: Consider cache control extensions as well here
    private isolated function isCacheableResponse(Response inboundResp) returns boolean {
        ResponseCacheControl? respCC = inboundResp.cacheControl;
        boolean allowedByCacheControl = false;

        if respCC is ResponseCacheControl {
            if respCC.maxAge >= 0d || (self.isShared && (respCC.sMaxAge >= 0d)) || !respCC.isPrivate {
                allowedByCacheControl = true;
            }
        }

        return allowedByCacheControl || inboundResp.hasHeader(EXPIRES) || isCacheableStatusCode(inboundResp.statusCode);
    }

    // Stored responses are only read or changed under this object's lock; callers get copies they can change freely.
    isolated function getLatestResponse(string key) returns CacheHit? {
        Response storedResponse;
        Response copy;
        StoredPayload payload;
        lock {
            CacheEntry? entry = getStoredEntry(self.cache, key);
            if entry is () {
                return ();
            }
            storedResponse = entry.response;
            copy = copyResponseWithoutPayload(entry.response);
            payload = entry.payload;
        }
        // A stored payload is never changed, so it is copied after the lock is released.
        setCachedPayload(copy, toResponsePayload(payload));
        return {response: copy, stored: storedResponse};
    }

    isolated function updateByETag(string key, string etag, boolean weakComparison, Response validationResponse) {
        lock {
            CacheEntry? entry = getStoredEntry(self.cache, key);
            if entry is CacheEntry && matchesETag(entry.response, etag, weakComparison) {
                updateResponse(entry.response, validationResponse);
            }
        }
    }

    isolated function updateWithoutValidators(string key, Response storedResponse, Response validationResponse) {
        lock {
            CacheEntry? entry = getStoredEntry(self.cache, key);
            if entry is CacheEntry && entry.response === storedResponse && !storedResponse.hasHeader(ETAG) &&
                    !storedResponse.hasHeader(LAST_MODIFIED) {
                updateResponse(storedResponse, validationResponse);
            }
        }
    }

    isolated function remove(string key) {
        lock {
            if !self.cache.hasKey(key) {
                return;
            }
            cache:Error? result = self.cache.invalidate(key);
            if result is cache:Error {
                log:printDebug("Failed to remove the key: " + key + " from the HTTP cache.");
            }
        }
    }
}

isolated function isCacheableStatusCode(int statusCode) returns boolean {
    return statusCode == STATUS_OK || statusCode == STATUS_NON_AUTHORITATIVE_INFORMATION ||
           statusCode == STATUS_NO_CONTENT || statusCode == STATUS_PARTIAL_CONTENT ||
           statusCode == STATUS_MULTIPLE_CHOICES || statusCode == STATUS_MOVED_PERMANENTLY ||
           statusCode == STATUS_NOT_FOUND || statusCode == STATUS_METHOD_NOT_ALLOWED ||
           statusCode == STATUS_GONE || statusCode == STATUS_URI_TOO_LONG ||
           statusCode == STATUS_NOT_IMPLEMENTED;
}

isolated function storeEntry(cache:Cache cache, string key, CacheEntry entry) {
    cache:Error? result = cache.put(key, entry);
    if result is cache:Error {
        log:printDebug("Failed to add cached response with the key: " + key + " to the HTTP cache.");
    }
}

isolated function getStoredEntry(cache:Cache cache, string key) returns CacheEntry? {
    any|cache:Error cacheEntry = cache.get(key);
    return cacheEntry is CacheEntry ? cacheEntry : ();
}

isolated function matchesETag(Response response, string etag, boolean weakComparison) returns boolean {
    string|error etagHeader = response.getHeader(ETAG);
    if etagHeader !is string {
        return false;
    }
    if weakComparison {
        return weakValidatorEquals(etag, etagHeader);
    }
    return etagHeader == etag && !etag.startsWith(WEAK_VALIDATOR_TAG);
}

isolated function weakValidatorEquals(string etag1, string etag2) returns boolean {
    string validatorPortion1 = etag1.startsWith(WEAK_VALIDATOR_TAG) ? etag1.substring(2, etag1.length()) : etag1;
    string validatorPortion2 = etag2.startsWith(WEAK_VALIDATOR_TAG) ? etag2.substring(2, etag2.length()) : etag2;

    return validatorPortion1 == validatorPortion2;
}

isolated function getCacheKey(string httpMethod, string url) returns string {
    return string `${httpMethod.toUpperAscii()} ${url}`;
}
