/*
 * Copyright (c) 2024, WSO2 LLC. (http://www.wso2.org) All Rights Reserved.
 *
 * WSO2 LLC. licenses this file to you under the Apache License,
 * Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package io.ballerina.stdlib.http.compiler.staticcodeanalyzer;

/**
 * Identifies the static code rules of the Ballerina http package, which are defined in {@code rules.json}.
 */
public enum HttpRule {
    AVOID_DEFAULT_RESOURCE_ACCESSOR(1),
    AVOID_PERMISSIVE_CORS(2),
    AVOID_TRAVERSING_ATTACKS(3),
    AVOID_UNSECURE_REDIRECTIONS(4),
    AVOID_CREDENTIALED_WILDCARD_CORS(5),
    AVOID_DISABLED_TLS_VALIDATION(6),
    AVOID_WEAK_TLS_PROTOCOLS(7),
    AVOID_FORWARDING_CREDENTIALS_ON_REDIRECT(8),
    ENSURE_SECURE_COOKIE_CONFIGURATION(9),
    AVOID_DISABLED_AUTH_PROVIDER_TLS(10),
    ENSURE_JWT_VERIFICATION(11),
    ENSURE_AUTHORIZATION_SCOPES(12),
    AVOID_AUTHENTICATION_OVER_CLEARTEXT(13),
    AVOID_UNSECURE_CALLER_REDIRECTIONS(14),
    AVOID_UNLIMITED_REQUEST_BODY_SIZE(15),
    AVOID_CACHING_AUTHENTICATED_RESPONSES(16),
    AVOID_SERVER_VERSION_DISCLOSURE(17),
    AVOID_STALE_AUTHENTICATED_RESPONSES(18);

    private final int id;

    HttpRule(int id) {
        this.id = id;
    }

    public int getId() {
        return this.id;
    }
}
