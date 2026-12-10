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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A backend that declares a JSON response body longer than what it sends, then closes the connection, as a server
 * that goes away part-way through a response.
 */
public final class ExternTruncatedResponseTestUtil {

    private static final Map<Integer, ServerSocket> SERVERS = new ConcurrentHashMap<>();

    private ExternTruncatedResponseTestUtil() {
    }

    public static Object startTruncatingBackend(long port, long declaredLength, long sentLength) {
        try {
            ServerSocket serverSocket = new ServerSocket((int) port);
            SERVERS.put((int) port, serverSocket);
            Thread worker = new Thread(() -> serve(serverSocket, declaredLength, sentLength),
                                       "truncating-backend-" + port);
            worker.setDaemon(true);
            worker.start();
            return null;
        } catch (IOException e) {
            return ErrorCreator.createError(StringUtils.fromString("Failed to start the truncating backend on port "
                    + port + ": " + e.getMessage()));
        }
    }

    public static Object stopTruncatingBackend(long port) {
        ServerSocket serverSocket = SERVERS.remove((int) port);
        if (serverSocket == null) {
            return null;
        }
        try {
            serverSocket.close();
            return null;
        } catch (IOException e) {
            return ErrorCreator.createError(StringUtils.fromString("Failed to stop the truncating backend on port "
                    + port + ": " + e.getMessage()));
        }
    }

    private static void serve(ServerSocket serverSocket, long declaredLength, long sentLength) {
        while (!serverSocket.isClosed()) {
            try (Socket socket = serverSocket.accept()) {
                readRequestHead(socket.getInputStream());
                OutputStream out = socket.getOutputStream();
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + declaredLength
                        + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                byte[] chunk = new byte[8192];
                for (long written = 0; written < sentLength; ) {
                    int length = (int) Math.min(chunk.length, sentLength - written);
                    out.write(chunk, 0, length);
                    written += length;
                }
                out.flush();
            } catch (IOException e) {
                // Closing the server socket ends the loop; a client that went away needs nothing more.
            }
        }
    }

    private static void readRequestHead(InputStream in) throws IOException {
        byte[] end = {'\r', '\n', '\r', '\n'};
        int matched = 0;
        int b;
        while (matched < end.length && (b = in.read()) != -1) {
            matched = b == end[matched] ? matched + 1 : (b == '\r' ? 1 : 0);
        }
    }
}
