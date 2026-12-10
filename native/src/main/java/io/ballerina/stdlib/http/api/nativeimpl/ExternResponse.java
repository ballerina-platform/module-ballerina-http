/*
 * Copyright (c) 2019, WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
 *
 * WSO2 Inc. licenses this file to you under the Apache License,
 * Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package io.ballerina.stdlib.http.api.nativeimpl;

import io.ballerina.runtime.api.values.BObject;
import io.ballerina.stdlib.http.api.HttpUtil;

/**
 * Utilities related to HTTP response.
 *
 * @since 1.1.0
 */
public class ExternResponse {

    public static BObject createNewEntity(BObject responseObj) {
        return HttpUtil.createNewEntity(responseObj);
    }

    public static Object getEntity(BObject responseObj) {
        return HttpUtil.getEntity(responseObj, false, true, true);
    }

    public static BObject getEntityWithoutBodyAndHeaders(BObject responseObj) {
        return HttpUtil.getEntity(responseObj, false, false, false);
    }

    public static BObject getEntityWithBodyAndWithoutHeaders(BObject responseObj) {
        return HttpUtil.getEntity(responseObj, false, true, false);
    }

    public static void discardBody(BObject responseObj) {
        HttpUtil.discardInboundBody(responseObj, false);
    }

    public static void setEntity(BObject responseObj, BObject entityObj) {
        HttpUtil.setEntity(responseObj, entityObj, false, true);
    }

    public static void setEntityAndUpdateContentTypeHeader(BObject responseObj, BObject entityObj) {
        HttpUtil.setEntity(responseObj, entityObj, false, false);
    }

    private ExternResponse() {}
}
