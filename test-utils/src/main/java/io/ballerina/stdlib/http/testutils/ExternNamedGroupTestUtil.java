/*
 * Copyright (c) 2026, WSO2 LLC. (http://www.wso2.com).
 *
 * WSO2 LLC. licenses this file to you under the Apache License,
 * Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package io.ballerina.stdlib.http.testutils;

import io.ballerina.runtime.api.creators.ErrorCreator;
import io.ballerina.runtime.api.utils.StringUtils;
import io.ballerina.runtime.api.values.BString;

import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

import javax.net.ssl.SSLContext;

/**
 * Extern functions that report the named group a TLS 1.3 handshake with the HTTP module negotiates. The groups which
 * the other end of the connection supports are given in the order of preference, separated by colons.
 */
public final class ExternNamedGroupTestUtil {

    private ExternNamedGroupTestUtil() {}

    // Connects to a listener and returns the negotiated group.
    public static Object negotiateWithListener(int port, BString groups) {
        try {
            return StringUtils.fromString(NamedGroupPeer.connect(port, groups.getValue().split(":")));
        } catch (Exception e) {
            return ErrorCreator.createError(StringUtils.fromString("Handshake with port " + port + " failed: " + e));
        }
    }

    // Starts a server which a client under test can call. Its certificate and key are either in two PEM files or in a
    // PKCS12 keystore.
    public static Object startNamedGroupServer(int port, BString groups, BString certOrKeystore,
                                               BString keyOrPassword) {
        try {
            NamedGroupPeer.startServer(port, groups.getValue().split(":"), certOrKeystore.getValue(),
                    keyOrPassword.getValue());
            return null;
        } catch (Exception e) {
            return ErrorCreator.createError(StringUtils.fromString("Server on port " + port + " failed: " + e));
        }
    }

    // Stops the server and returns the group negotiated by the last connection, why its handshake failed, or an empty
    // string if there was no handshake.
    public static Object stopNamedGroupServer(int port) {
        try {
            return StringUtils.fromString(NamedGroupPeer.stopServer(port));
        } catch (Exception e) {
            return ErrorCreator.createError(StringUtils.fromString("Stopping port " + port + " failed: " + e));
        }
    }

    public static boolean isSupportedByJsse(BString group) {
        try {
            String[] groups = SSLContext.getDefault().getSupportedSSLParameters().getNamedGroups();
            return groups != null && Arrays.asList(groups).contains(group.getValue());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
