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
    private final OAuth2ProviderCell cell = new;
    private final OAuth2ProviderGate gate = new;

    # Initializes the `http:ClientOAuth2Handler` object.
    #
    # + config - The `http:OAuth2GrantConfig` instance
    public isolated function init(OAuth2GrantConfig config) {
        self.grantConfig = config.cloneReadOnly();
    }

    // Generates the access token, creating the OAuth2 provider on first use. A failure while creating the provider
    // (e.g., an unreachable token endpoint) is returned as an error and retried on the next call. Calls that arrive
    // while a provider is being created wait for that attempt and share its result, so that one token grant is sent
    // for them. Once the provider exists, calls do not take any lock around the token request.
    private isolated function generateToken() returns string|error {
        [oauth2:ClientOAuth2Provider?, int] [existing, attempts] = self.cell.get();
        if existing is oauth2:ClientOAuth2Provider {
            return existing.generateToken();
        }
        oauth2:ClientOAuth2Provider|error provider = self.gate.getOrCreate(self.grantConfig, self.cell, attempts);
        if provider is error {
            return provider;
        }
        return provider.generateToken();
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

// Holds the provider and the number of finished creation attempts. The lock is only held for the short reads and
// writes, never across a token request.
isolated class OAuth2ProviderCell {

    private oauth2:ClientOAuth2Provider? provider = ();
    private int attempts = 0;
    private string failure = "";

    isolated function get() returns [oauth2:ClientOAuth2Provider?, int] {
        lock {
            return [self.provider, self.attempts];
        }
    }

    isolated function failureMessage() returns string {
        lock {
            return self.failure;
        }
    }

    isolated function storeResult(oauth2:ClientOAuth2Provider|error result) {
        lock {
            self.attempts += 1;
            if result is error {
                self.failure = result.message();
            } else {
                self.provider = result;
            }
        }
    }
}

// Lets one call at a time create the provider. A call that waited for another one to finish its attempt does not
// start a new one: it takes the provider that was created, or reports the failure of that attempt.
isolated class OAuth2ProviderGate {

    isolated function getOrCreate(OAuth2GrantConfig & readonly config, OAuth2ProviderCell cell, int seenAttempts)
            returns oauth2:ClientOAuth2Provider|error {
        lock {
            [oauth2:ClientOAuth2Provider?, int] [existing, attempts] = cell.get();
            if existing is oauth2:ClientOAuth2Provider {
                return existing;
            }
            if attempts > seenAttempts {
                return error(cell.failureMessage());
            }
            oauth2:ClientOAuth2Provider|error created = trap new(config);
            cell.storeResult(created);
            return created;
        }
    }
}
