/*
 * Copyright (c) 2026, WSO2 LLC. (https://www.wso2.com).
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
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package io.ballerina.stdlib.http.testutils;

import io.ballerina.runtime.api.creators.ErrorCreator;
import io.ballerina.runtime.api.utils.StringUtils;
import io.ballerina.runtime.api.values.BString;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Sends a request that declares a body longer than what it sends, then closes the connection, as a client that goes
 * away part-way through an upload.
 */
public final class ExternTruncatedRequestTestUtil {

    // Long enough for the listener to read what was sent before the connection drops.
    private static final int HOLD_MILLIS = 300;

    private ExternTruncatedRequestTestUtil() {
    }

    public static Object sendTruncatedRequest(long port, BString path, long declaredLength, long sentLength) {
        try (Socket socket = new Socket("localhost", (int) port)) {
            OutputStream out = socket.getOutputStream();
            out.write(("POST " + path.getValue() + " HTTP/1.1\r\nHost: localhost:" + port
                    + "\r\nContent-Type: application/json\r\nContent-Length: " + declaredLength + "\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            byte[] chunk = new byte[8192];
            Arrays.fill(chunk, (byte) ' ');
            chunk[0] = '[';
            for (long written = 0; written < sentLength; ) {
                int length = (int) Math.min(chunk.length, sentLength - written);
                out.write(chunk, 0, length);
                chunk[0] = ' ';
                written += length;
            }
            out.flush();
            Thread.sleep(HOLD_MILLIS);
            return null;
        } catch (IOException e) {
            return ErrorCreator.createError(StringUtils.fromString("Truncated request to port " + port + " failed: "
                    + e.getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ErrorCreator.createError(StringUtils.fromString("Interrupted while sending a truncated request"));
        }
    }
}
