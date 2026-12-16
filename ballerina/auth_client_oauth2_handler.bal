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

import ballerina/oauth2;

# Defines the OAuth2 handler for client authentication.
public isolated client class ClientOAuth2Handler {

    private final OAuth2GrantConfig & readonly grantConfig;
    // The `oauth2:ClientOAuth2Provider` fetches the first access token (and panics on failure) when it is
    // initialized. Hence, it is created lazily on first use, so that an unreachable token endpoint results in a
    // `ClientAuthError` from the call instead of a panic from the client initialization.
    private oauth2:ClientOAuth2Provider? provider = ();

    # Initializes the `http:ClientOAuth2Handler` object.
    #
    # + config - The `http:OAuth2GrantConfig` instance
    public isolated function init(OAuth2GrantConfig config) {
        self.grantConfig = config.cloneReadOnly();
    }

    // Generates the access token, creating the OAuth2 provider on first use. A failure while creating the provider
    // (e.g., an unreachable token endpoint) is returned as an error and retried on the next call. The lock only guards
    // the `provider` field, so that calls do not queue behind a token request.
    private isolated function generateToken() returns string|error {
        oauth2:ClientOAuth2Provider? existing = ();
        lock {
            existing = self.provider;
        }
        if existing is oauth2:ClientOAuth2Provider {
            return existing.generateToken();
        }
        oauth2:ClientOAuth2Provider|error created = trap new(self.grantConfig);
        if created is error {
            return created;
        }
        lock {
            // Another call may have created the provider meanwhile; keep that one.
            oauth2:ClientOAuth2Provider? current = self.provider;
            if current is () {
                self.provider = created;
            }
        }
        return created.generateToken();
    }

    # Enrich the request with the relevant authentication requirements.
    #
    # + req - The `http:Request` instance
    # + return - The updated `http:Request` instance or else an `http:ClientAuthError` in case of an error
    remote isolated function enrich(Request req) returns Request|ClientAuthError {
        string|error result = self.generateToken();
        if result is string {
            req.setHeader(AUTH_HEADER, AUTH_SCHEME_BEARER + " " + result);
            return req;
        } else {
            return prepareClientAuthError("Failed to enrich request with OAuth2 token.", result);
        }
    }

    # Enrich the headers map with the relevant authentication requirements.
    #
    # + headers - The headers map
    # + return - The updated headers map or else an `http:ClientAuthError` in case of an error
    public isolated function enrichHeaders(map<string|string[]> headers) returns map<string|string[]>|ClientAuthError {
        string|error result = self.generateToken();
        if result is string {
            headers[AUTH_HEADER] = AUTH_SCHEME_BEARER + " " + result;
            return headers;
        } else {
            return prepareClientAuthError("Failed to enrich headers with OAuth2 token.", result);
        }
    }

    # Returns the headers map with the relevant authentication requirements.
    #
    # + return - The updated headers map or else an `http:ClientAuthError` in case of an error
    public isolated function getSecurityHeaders() returns map<string|string[]>|ClientAuthError {
        string|error result = self.generateToken();
        if result is string {
            map<string|string[]> headers = {};
            headers[AUTH_HEADER] = AUTH_SCHEME_BEARER + " " + result;
            return headers;
        } else {
            return prepareClientAuthError("Failed to enrich headers with OAuth2 token.", result);
        }
    }
}
