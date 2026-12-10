/*
 * Copyright (c) 2026, WSO2 LLC. (http://www.wso2.com) All Rights Reserved.
 *
 * WSO2 LLC. licenses this file to you under the Apache License,
 * Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License.
 * You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package io.ballerina.stdlib.http.api.logging.util;

/**
 * Log file rotation policy.
 *
 * @since 2.16.0
 */
public enum RotationPolicy {
    /**
     * Never rotate. Used internally when a log file is configured without a {@code rotation} table.
     */
    NONE,

    /**
     * Rotate when the file size exceeds maxFileSize bytes.
     */
    SIZE_BASED,

    /**
     * Rotate when maxAge seconds have elapsed since the file was opened.
     */
    TIME_BASED,

    /**
     * Rotate when either size OR time threshold is reached — whichever comes first.
     * Default policy.
     */
    BOTH
}
