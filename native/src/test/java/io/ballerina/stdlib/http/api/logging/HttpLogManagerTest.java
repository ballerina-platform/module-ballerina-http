/*
 * Copyright (c) 2021, WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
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
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package io.ballerina.stdlib.http.api.logging;

import io.ballerina.runtime.api.values.BMap;
import io.ballerina.runtime.api.values.BString;
import io.ballerina.stdlib.http.api.TestUtils;
import io.ballerina.stdlib.http.api.logging.accesslog.HttpRollingFileHandler;
import io.ballerina.stdlib.http.api.logging.formatters.HttpAccessLogFormatter;
import io.ballerina.stdlib.http.api.logging.formatters.HttpTraceLogFormatter;
import io.ballerina.stdlib.http.api.logging.formatters.JsonLogFormatter;
import org.junit.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.util.logging.ConsoleHandler;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.SocketHandler;

import static io.ballerina.stdlib.http.api.HttpConstants.HTTP_LOGGING_PROTOCOL;
import static io.ballerina.stdlib.http.api.HttpConstants.HTTP_LOG_CONSOLE;
import static io.ballerina.stdlib.http.api.HttpConstants.HTTP_LOG_FILE_PATH;
import static io.ballerina.stdlib.http.api.HttpConstants.HTTP_TRACE_LOG_HOST;
import static io.ballerina.stdlib.http.api.HttpConstants.HTTP_TRACE_LOG_PORT;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A unit test class for Http module HttpLogManager class functions.
 */
public class HttpLogManagerTest {

    File tempLogTestFile;
    File tempAccessLogTestFile;

    @BeforeClass
    public void setup() throws IOException {
        tempLogTestFile = File.createTempFile("logTestFile", ".txt");
        tempAccessLogTestFile = File.createTempFile("accessLogTestFile", ".txt");
    }

    @Test
    public void testHttpLogManagerWithTraceLogConsole1() throws IOException {
        BMap traceLogAdvancedConfig = mock(BMap.class);
        when(traceLogAdvancedConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(true);
        BString host = mock(BString.class);
        long port = 0;
        when(host.getValue()).thenReturn("testHost");
        when(traceLogAdvancedConfig.getStringValue(HTTP_TRACE_LOG_HOST)).thenReturn(host);
        when(traceLogAdvancedConfig.getIntValue(HTTP_TRACE_LOG_PORT)).thenReturn(port);

        BMap accessLogConfig = mock(BMap.class);
        when(accessLogConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(false);

        HttpLogManager httpLogManager = new HttpLogManager(false, traceLogAdvancedConfig,
                accessLogConfig, HTTP_LOGGING_PROTOCOL);
        Handler[] handlers = httpLogManager.httpTraceLogger.getHandlers();
        Assert.assertTrue(handlers.length > 0);
        Handler handler = handlers[handlers.length - 1];
        Assert.assertTrue(handler instanceof ConsoleHandler);
        Assert.assertTrue(handler.getFormatter() instanceof HttpTraceLogFormatter);
        Assert.assertEquals(Level.FINEST, handler.getLevel());
    }

    @Test
    public void testHttpLogManagerWithTraceLogConsole2() throws IOException {
        BMap traceLogAdvancedConfig = mock(BMap.class);
        when(traceLogAdvancedConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(false);
        BString host = mock(BString.class);
        long port = 0;
        when(host.getValue()).thenReturn("testHost");
        when(traceLogAdvancedConfig.getStringValue(HTTP_TRACE_LOG_HOST)).thenReturn(host);
        when(traceLogAdvancedConfig.getIntValue(HTTP_TRACE_LOG_PORT)).thenReturn(port);

        BMap accessLogConfig = mock(BMap.class);
        when(accessLogConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(false);

        HttpLogManager httpLogManager = new HttpLogManager(true, traceLogAdvancedConfig,
                accessLogConfig, HTTP_LOGGING_PROTOCOL);
        Handler[] handlers = httpLogManager.httpTraceLogger.getHandlers();
        Assert.assertTrue(handlers.length > 0);
        Handler handler = handlers[handlers.length - 1];
        Assert.assertTrue(handler instanceof ConsoleHandler);
        Assert.assertTrue(handler.getFormatter() instanceof HttpTraceLogFormatter);
        Assert.assertEquals(Level.FINEST, handler.getLevel());
    }

    @Test
    public void testHttpLogManagerWithTraceLogConsole3() throws IOException {
        BMap traceLogAdvancedConfig = mock(BMap.class);
        when(traceLogAdvancedConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(true);
        BString host = mock(BString.class);
        long port = 0;
        when(host.getValue()).thenReturn("testHost");
        when(traceLogAdvancedConfig.getStringValue(HTTP_TRACE_LOG_HOST)).thenReturn(host);
        when(traceLogAdvancedConfig.getIntValue(HTTP_TRACE_LOG_PORT)).thenReturn(port);

        BMap accessLogConfig = mock(BMap.class);
        when(accessLogConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(false);

        HttpLogManager httpLogManager = new HttpLogManager(true, traceLogAdvancedConfig,
                accessLogConfig, HTTP_LOGGING_PROTOCOL);
        Handler[] handlers = httpLogManager.httpTraceLogger.getHandlers();
        Assert.assertTrue(handlers.length > 0);
        Handler handler = handlers[handlers.length - 1];
        Assert.assertTrue(handler instanceof ConsoleHandler);
        Assert.assertTrue(handler.getFormatter() instanceof HttpTraceLogFormatter);
        Assert.assertEquals(Level.FINEST, handler.getLevel());
    }

    @Test
    public void testHttpLogManagerWithTraceLogFile() throws IOException {
        BMap traceLogAdvancedConfig = mock(BMap.class);
        when(traceLogAdvancedConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(false);
        BString traceFilePath = mock(BString.class);
        BString host = mock(BString.class);
        String path = tempLogTestFile.getPath();
        long port = TestUtils.SOCKET_SERVER_PORT;
        when(traceFilePath.getValue()).thenReturn(path);
        when(host.getValue()).thenReturn("");
        when(traceLogAdvancedConfig.getStringValue(HTTP_LOG_FILE_PATH)).thenReturn(traceFilePath);
        when(traceLogAdvancedConfig.getStringValue(HTTP_TRACE_LOG_HOST)).thenReturn(host);
        when(traceLogAdvancedConfig.getIntValue(HTTP_TRACE_LOG_PORT)).thenReturn(port);

        BMap accessLogConfig = mock(BMap.class);
        when(accessLogConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(false);

        HttpLogManager httpLogManager = new HttpLogManager(false, traceLogAdvancedConfig,
                accessLogConfig, HTTP_LOGGING_PROTOCOL);
        Handler[] handlers = httpLogManager.httpTraceLogger.getHandlers();
        Assert.assertTrue(handlers.length > 0);
        Handler handler = handlers[handlers.length - 1];
        Assert.assertTrue(handler instanceof HttpRollingFileHandler);
        Assert.assertTrue(handler.getFormatter() instanceof HttpTraceLogFormatter);
        Assert.assertEquals(Level.FINEST, handler.getLevel());
    }

    @Test
    public void testHttpLogManagerWithTraceLogSocket() throws IOException {
        BMap traceLogAdvancedConfig = mock(BMap.class);
        when(traceLogAdvancedConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(false);
        BString host = mock(BString.class);
        long port = TestUtils.SOCKET_SERVER_PORT;
        ServerSocket serverSocket = new ServerSocket(TestUtils.SOCKET_SERVER_PORT);
        when(host.getValue()).thenReturn("localhost");
        when(traceLogAdvancedConfig.getStringValue(HTTP_LOG_FILE_PATH)).thenReturn(null);
        when(traceLogAdvancedConfig.getStringValue(HTTP_TRACE_LOG_HOST)).thenReturn(host);
        when(traceLogAdvancedConfig.getIntValue(HTTP_TRACE_LOG_PORT)).thenReturn(port);

        BMap accessLogConfig = mock(BMap.class);
        when(accessLogConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(false);

        HttpLogManager httpLogManager = new HttpLogManager(false, traceLogAdvancedConfig,
                accessLogConfig, HTTP_LOGGING_PROTOCOL);
        Handler[] handlers = httpLogManager.httpTraceLogger.getHandlers();
        Assert.assertTrue(handlers.length > 0);
        Handler handler = handlers[handlers.length - 1];
        Assert.assertTrue(handler instanceof SocketHandler);
        Assert.assertTrue(handler.getFormatter() instanceof JsonLogFormatter);
        Assert.assertEquals(Level.FINEST, handler.getLevel());
        serverSocket.close();
    }

    @Test
    public void testHttpLogManagerWithAccessLogConsole() throws IOException {
        BMap traceLogAdvancedConfig = mock(BMap.class);
        when(traceLogAdvancedConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(false);
        BString host = mock(BString.class);
        long port = 0;
        when(host.getValue()).thenReturn("");
        when(traceLogAdvancedConfig.getStringValue(HTTP_LOG_FILE_PATH)).thenReturn(null);
        when(traceLogAdvancedConfig.getStringValue(HTTP_TRACE_LOG_HOST)).thenReturn(host);
        when(traceLogAdvancedConfig.getIntValue(HTTP_TRACE_LOG_PORT)).thenReturn(port);

        BMap accessLogConfig = mock(BMap.class);
        when(accessLogConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(true);

        HttpLogManager httpLogManager = new HttpLogManager(false, traceLogAdvancedConfig,
                accessLogConfig, HTTP_LOGGING_PROTOCOL);
        Assert.assertEquals(httpLogManager.httpAccessLogger.getLevel(), Level.INFO);
        Handler[] handlers = httpLogManager.httpAccessLogger.getHandlers();
        Assert.assertTrue(handlers.length > 0);
        Handler handler = handlers[handlers.length - 1];
        Assert.assertTrue(handler instanceof ConsoleHandler);
        Assert.assertTrue(handler.getFormatter() instanceof HttpAccessLogFormatter);
        Assert.assertEquals(Level.INFO, handler.getLevel());
    }

    @Test
    public void testHttpLogManagerWithAccessLogFile() throws IOException {
        BMap traceLogAdvancedConfig = mock(BMap.class);
        when(traceLogAdvancedConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(false);
        BString host = mock(BString.class);
        BString accessFilePath = mock(BString.class);
        String path = tempAccessLogTestFile.getPath();
        long port = 0;
        when(accessFilePath.getValue()).thenReturn(path);
        when(host.getValue()).thenReturn("");
        when(traceLogAdvancedConfig.getStringValue(HTTP_TRACE_LOG_HOST)).thenReturn(host);
        when(traceLogAdvancedConfig.getIntValue(HTTP_TRACE_LOG_PORT)).thenReturn(port);

        BMap accessLogConfig = mock(BMap.class);
        when(accessLogConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(false);
        when(accessLogConfig.getStringValue(HTTP_LOG_FILE_PATH)).thenReturn(accessFilePath);

        HttpLogManager httpLogManager = new HttpLogManager(false, traceLogAdvancedConfig,
                accessLogConfig, HTTP_LOGGING_PROTOCOL);
        Assert.assertEquals(httpLogManager.httpAccessLogger.getLevel(), Level.INFO);
        Handler[] handlers = httpLogManager.httpAccessLogger.getHandlers();
        Assert.assertTrue(handlers.length > 0);
        Handler handler = handlers[handlers.length - 1];
        Assert.assertTrue(handler instanceof HttpRollingFileHandler);
        Assert.assertTrue(handler.getFormatter() instanceof HttpAccessLogFormatter);
        Assert.assertEquals(Level.INFO, handler.getLevel());
    }

    @Test (expectedExceptions = IOException.class,
            expectedExceptionsMessageRegExp = "Failed to setup HTTP trace log file handler: .*")
    public void testHttpLogManagerWithInvalidTraceLogFilePath() throws IOException {
        BMap traceLogAdvancedConfig = mock(BMap.class);
        when(traceLogAdvancedConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(false);
        BString traceFilePath = mock(BString.class);
        BString host = mock(BString.class);
        BString accessFilePath = mock(BString.class);
        // A path below a regular file is invalid on any OS (a missing parent directory would be created)
        String path = tempLogTestFile.getPath() + File.separator + "logTestFile.txt";
        long port = 0;
        when(traceFilePath.getValue()).thenReturn(path);
        when(accessFilePath.getValue()).thenReturn("");
        when(host.getValue()).thenReturn("");
        when(traceLogAdvancedConfig.getStringValue(HTTP_LOG_FILE_PATH)).thenReturn(traceFilePath);
        when(traceLogAdvancedConfig.getStringValue(HTTP_TRACE_LOG_HOST)).thenReturn(host);
        when(traceLogAdvancedConfig.getIntValue(HTTP_TRACE_LOG_PORT)).thenReturn(port);

        BMap accessLogConfig = mock(BMap.class);
        when(accessLogConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(false);
        when(accessLogConfig.getStringValue(HTTP_LOG_FILE_PATH)).thenReturn(accessFilePath);

        HttpLogManager httpLogManager = new HttpLogManager(false, traceLogAdvancedConfig,
                accessLogConfig, HTTP_LOGGING_PROTOCOL);
    }

    @Test (expectedExceptions = IOException.class, expectedExceptionsMessageRegExp = "Failed to setup HTTP .* log "
            + "file handler: The log file is already used by another HTTP log handler: .*shared-log-file\\.log")
    public void testHttpLogManagerWithTraceAndAccessLogsOnOneFile() throws IOException {
        // Neither log has a rotation config, so both open the same file with a lock and the second one is rejected.
        String sharedPath = java.nio.file.Files.createTempDirectory("http-shared-log").resolve("shared-log-file.log")
                .toString();
        BMap traceLogAdvancedConfig = mock(BMap.class);
        when(traceLogAdvancedConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(false);
        BString traceFilePath = mock(BString.class);
        BString accessFilePath = mock(BString.class);
        BString host = mock(BString.class);
        when(traceFilePath.getValue()).thenReturn(sharedPath);
        when(accessFilePath.getValue()).thenReturn(sharedPath);
        when(host.getValue()).thenReturn("");
        when(traceLogAdvancedConfig.getStringValue(HTTP_LOG_FILE_PATH)).thenReturn(traceFilePath);
        when(traceLogAdvancedConfig.getStringValue(HTTP_TRACE_LOG_HOST)).thenReturn(host);
        when(traceLogAdvancedConfig.getIntValue(HTTP_TRACE_LOG_PORT)).thenReturn(0L);

        BMap accessLogConfig = mock(BMap.class);
        when(accessLogConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(false);
        when(accessLogConfig.getStringValue(HTTP_LOG_FILE_PATH)).thenReturn(accessFilePath);

        new HttpLogManager(false, traceLogAdvancedConfig, accessLogConfig, HTTP_LOGGING_PROTOCOL);
    }

    @Test (expectedExceptions = IOException.class,
            expectedExceptionsMessageRegExp = "Failed to connect to testHost:8080")
    public void testHttpLogManagerWithNonExistingSocket() throws IOException {
        BMap traceLogAdvancedConfig = mock(BMap.class);
        when(traceLogAdvancedConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(false);
        BString host = mock(BString.class);
        long port = 8080;
        when(host.getValue()).thenReturn("testHost");
        when(traceLogAdvancedConfig.getStringValue(HTTP_TRACE_LOG_HOST)).thenReturn(host);
        when(traceLogAdvancedConfig.getIntValue(HTTP_TRACE_LOG_PORT)).thenReturn(port);

        BMap accessLogConfig = mock(BMap.class);
        when(accessLogConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(false);

        HttpLogManager httpLogManager = new HttpLogManager(false, traceLogAdvancedConfig,
                accessLogConfig, HTTP_LOGGING_PROTOCOL);
    }

    @Test (expectedExceptions = IOException.class,
            expectedExceptionsMessageRegExp = "Failed to setup HTTP access log file handler: .*")
    public void testHttpLogManagerWithInvalidAccessLogPath() throws IOException {
        BMap traceLogAdvancedConfig = mock(BMap.class);
        when(traceLogAdvancedConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(false);
        BString host = mock(BString.class);
        BString accessFilePath = mock(BString.class);
        // A path below a regular file is invalid on any OS (a missing parent directory would be created)
        String path = tempLogTestFile.getPath() + File.separator + "logTestFile.txt";
        long port = 0;
        when(accessFilePath.getValue()).thenReturn(path);
        when(host.getValue()).thenReturn("");
        when(traceLogAdvancedConfig.getStringValue(HTTP_TRACE_LOG_HOST)).thenReturn(host);
        when(traceLogAdvancedConfig.getIntValue(HTTP_TRACE_LOG_PORT)).thenReturn(port);

        BMap accessLogConfig = mock(BMap.class);
        when(accessLogConfig.getBooleanValue(HTTP_LOG_CONSOLE)).thenReturn(false);
        when(accessLogConfig.getStringValue(HTTP_LOG_FILE_PATH)).thenReturn(accessFilePath);


        HttpLogManager httpLogManager = new HttpLogManager(false, traceLogAdvancedConfig,
                accessLogConfig, HTTP_LOGGING_PROTOCOL);
    }

    @AfterClass
    public void cleanUp() throws IOException {
        tempLogTestFile.deleteOnExit();
        tempAccessLogTestFile.deleteOnExit();
        new File(tempLogTestFile.getPath() + ".lck").deleteOnExit();
        new File(tempAccessLogTestFile.getPath() + ".lck").deleteOnExit();
    }

}
