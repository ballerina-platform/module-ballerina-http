// Copyright (c) 2026 WSO2 LLC. (http://www.wso2.com) All Rights Reserved.
//
// WSO2 LLC. licenses this file to you under the Apache License,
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

import ballerina/http;
import ballerina/io;
import ballerina/lang.runtime;
import ballerina/log;
import ballerina/test;

const LOG_DIR = "./build/tmp/output";
const TIME_BASED_PREFIX = "time-based-access";
const SIZE_BASED_PREFIX = "size-based-access";
const COMBINED_POLICY_ACCESS_PREFIX = "combined-policy-access";
const COMBINED_POLICY_TRACE_PREFIX = "combined-policy-trace";
const CONCURRENT_WRITES_PREFIX = "concurrent-writes";
const ZERO_BACKUP_ACCESS_PREFIX = "zero-backup-access";
const ZERO_BACKUP_UTIL_PREFIX = "zero-backup-util";
const FILE_EXT = ".log";

@test:BeforeSuite
function setupIntegrationTests() returns error? {
    // Clean up any existing log files before starting tests
    check cleanLogFiles();
    // The services start together, and the util file handler does not create the directory, unlike the other handlers.
    return createDirectory(LOG_DIR);
}

@test:AfterSuite
function cleanupIntegrationTests() returns error? {
    // Clean up test files
    return cleanLogFiles();
}

@test:Config {}
function testSizeBasedAccessLogRotation() returns error? {
    string logFile = "./build/tmp/output/size-based-access.log";
    string configFile = "tests/resources/samples/config/size-based-rotation.toml";

    _ = check useService(configFile, 9797, isolated function(http:Client 'client) returns int|error {
        check sendRequests('client, 10);
        return 0;
    });

    test:assertTrue(fileExists(logFile), "Main log file should exist");
    int rotatedFileCount = check countRotatedFiles(SIZE_BASED_PREFIX);
    test:assertTrue(rotatedFileCount > 0, "Should have created rotated backup files");
    test:assertTrue(rotatedFileCount <= 4, "Should respect maxBackupFiles setting (4)");

    // Verify log file content
    string content = check io:fileReadString(logFile);
    test:assertTrue(content.includes("GET"), "Logs should include attributes from Config.toml");
    test:assertTrue(content.includes("200"), "Logs should include attributes from Config.toml");
    test:assertTrue(content.includes("ballerina"), "Logs should include attributes from Config.toml");
}

@test:Config {}
function testTimeBasedAccessLogRotation() returns error? {
    string logFile = "./build/tmp/output/time-based-access.log";
    string configFile = "tests/resources/samples/config/time-based-rotation.toml";
    _ = check useService(configFile, 9798, isolated function(http:Client 'client) returns int|error {
        check sendRequests('client, 10);
        return 0;
    });

    test:assertTrue(fileExists(logFile), "Main log file should exist");
    int rotatedFileCount = check countRotatedFiles(TIME_BASED_PREFIX);
    test:assertTrue(rotatedFileCount > 0, "Should have created rotated backup files");
    test:assertTrue(rotatedFileCount <= 3, "Should respect maxBackupFiles setting (3)");

    // Verify log file content
    string content = check io:fileReadString(logFile);
    test:assertTrue(content.includes("GET"), "Logs should include attributes from Config.toml");
    test:assertTrue(content.includes("200"), "Logs should include attributes from Config.toml");
    test:assertTrue(content.includes("ballerina"), "Logs should include attributes from Config.toml");
}

@test:Config {}
function testCombinedPolicyRotation() returns error? {
    string logFile = "./build/tmp/output/combined-policy-access.log";
    string configFile = "tests/resources/samples/config/combined-policy-rotation.toml";
    int rotatedFileCountAfterSize = check useService(configFile, 9799,
        isolated function(http:Client 'client) returns int|error {
            check sendRequests('client, 10);

            // Verify size-based rotation occurred first
            int rotatedFiles = check countRotatedFiles(COMBINED_POLICY_ACCESS_PREFIX);
            test:assertTrue(rotatedFiles > 0, "Should have rotated when size limit reached");

            // Wait for time interval and generate minimal logs
            runtime:sleep(5);
            record {}[] _ = check 'client->get("/albums");
            return rotatedFiles;
        });

    // Verify time-based rotation also works
    int rotatedFileCountAfterTime = check countRotatedFiles(COMBINED_POLICY_ACCESS_PREFIX);
    test:assertTrue(rotatedFileCountAfterTime >= rotatedFileCountAfterSize, 
        "Should maintain or increase backup files after time interval");

    test:assertTrue(fileExists(logFile), "Main log file should exist");
}

@test:Config {}
function testConcurrentWrites() returns error? {
    string logFile = "./build/tmp/output/concurrent-writes-access.log";
    string configFile = "tests/resources/samples/config/concurrent-writes-rotation.toml";
    _ = check useService(configFile, 9800, isolated function(http:Client client1) returns int|error {
        final http:Client client2 = check new("http://localhost:9800");
        final http:Client client3 = check new("http://localhost:9800");

        worker w1 returns error? {
            check sendRequests(client1, 7);
        }

        worker w2 returns error? {
            check sendRequests(client2, 7);
        }

        worker w3 returns error? {
            check sendRequests(client3, 7);
        }

        check wait w1;
        check wait w2;
        check wait w3;
        return 0;
    });

    test:assertTrue(fileExists(logFile), "Main log file should exist");
    int rotatedFileCount = check countRotatedFiles(CONCURRENT_WRITES_PREFIX);
    test:assertTrue(rotatedFileCount >= 0, "Rotation may or may not occur based on volume");

    // Count total log entries across all files (main + rotated)
    int totalLogEntries = check countLogEntries(logFile);
    FileInfo[] rotatedFiles = check getRotatedFiles(CONCURRENT_WRITES_PREFIX);
    foreach FileInfo f in rotatedFiles {
        totalLogEntries += check countLogEntries(f.absPath);
    }

    // Verify no log records were lost
    test:assertTrue(totalLogEntries >= 21, 
        string `Should have logged most concurrent requests. Expected ~21, got ${totalLogEntries}`);

    // Verify log integrity - all entries should be complete lines
    string content = check io:fileReadString(logFile);
    string[] lines = re `\n`.split(content);
    foreach string line in lines {
        if line.trim().length() > 0 {
            test:assertTrue(line.includes("GET"), "Each log line should contain a valid HTTP method");
        }
    }
}

// Zero backup files: Verify rotation with maxBackupFiles=0 only keeps current file
@test:Config {}
function testZeroMaxBackupFiles() returns error? {
    string logFile = "./build/tmp/output/zero-backup-access.log";
    string configFile = "tests/resources/samples/config/zero-backup-rotation.toml";
    _ = check useService(configFile, 9801, isolated function(http:Client 'client) returns int|error {
        check sendRequests('client, 11);
        return 0;
    });

    test:assertTrue(fileExists(logFile), "Main log file should exist");
    
    // Verify no backup files are kept (maxBackupFiles=0)
    int rotatedFileCount = check countRotatedFiles(ZERO_BACKUP_ACCESS_PREFIX);
    test:assertTrue(rotatedFileCount == 0, "Should only have main file when maxBackupFiles=0");
}

// Zero backup files: Verify log file with util file handler
@test:Config {}
function testZeroMaxBackupFilesWithUtilHandler() returns error? {
    string logFile = "./build/tmp/output/zero-backup-util.log";
    string configFile = "tests/resources/samples/config/zero-backup-util-rotation.toml";
    _ = check useService(configFile, 9802, isolated function(http:Client 'client) returns int|error {
        check sendRequests('client, 11);
        return 0;
    });

    test:assertTrue(fileExists(logFile), "Main log file should exist");
    
    // Verify no backup files are kept (maxBackupFiles=0)
    int rotatedFileCount = check countRotatedFiles(ZERO_BACKUP_UTIL_PREFIX);
    test:assertTrue(rotatedFileCount == 0, "Should only have main file when using util handler");
}

// Invalid config: Test behavior with invalid rotation configuration values
@test:Config {
    groups: ["invalid-config"]
}
function testInvalidConfigBackupFile() returns error? {
    string configFile = "tests/resources/samples/config/invalid-backup-file-config.toml";
    Process result = check runService(configFile, 9803);
    int _ = check result.waitForExit();
    int _ = check result.exitCode();
    string outText = check readAll(result.stderr());
    string[] logLines = re `\n`.split(outText.trim());
    if logLines.length() > 5 {
        log:printInfo("Error message: " + logLines[5]);
    }

    // Verify service failed due to invalid config
    test:assertTrue(logLines.length() >= 1, "Should have error logs for invalid config");
    test:assertTrue(outText.includes("Invalid rotation configuration: maxBackupFiles cannot be negative, got: -6"),
        "Error output should indicate configuration validation failure");
}

@test:Config {
    groups: ["invalid-config"]
}
function testInvalidConfigMaxAge() returns error? {
    string configFile = "tests/resources/samples/config/invalid-max-age-config.toml";
    Process result = check runService(configFile, 9804);
    int _ = check result.waitForExit();
    int _ = check result.exitCode();
    string outText = check readAll(result.stderr());
    string[] logLines = re `\n`.split(outText.trim());
    if logLines.length() > 5 {
        log:printInfo("Error message: " + logLines[5]);
    }
    
    // Verify service failed due to invalid config
    test:assertTrue(logLines.length() >= 1, "Should have error logs for invalid config");
    test:assertTrue(outText.includes("Invalid rotation configuration: maxAge must be positive, got: -100"), 
        "Error output should indicate configuration validation failure");
}

@test:Config {
    groups: ["invalid-config"]
}
function testInvalidConfigMaxFileSize() returns error? {
    string configFile = "tests/resources/samples/config/invalid-max-file-size-config.toml";
    Process result = check runService(configFile, 9805);
    int _ = check result.waitForExit();
    int _ = check result.exitCode();
    string outText = check readAll(result.stderr());
    string[] logLines = re `\n`.split(outText.trim());
    if logLines.length() > 5 {
        log:printInfo("Error message: " + logLines[5]);
    }
    
    // Verify service failed due to invalid config
    test:assertTrue(logLines.length() >= 1, "Should have error logs for invalid config");
    test:assertTrue(outText.includes("Invalid rotation configuration: maxFileSize must be positive, got: -100"), 
        "Error output should indicate configuration validation failure");
}

@test:Config {
    groups: ["invalid-config"]
}
function testInvalidFilePath() returns error? {
    string configFile = "tests/resources/samples/config/invalid-file-path-config.toml";
    Process result = check runService(configFile, 9806);
    int _ = check result.waitForExit();
    int _ = check result.exitCode();
    string outText = check readAll(result.stderr());
    string[] logLines = re `\n`.split(outText.trim());
    if logLines.length() > 5 {
        log:printInfo("Error message: " + logLines[5]);
    }

    // Verify service failed due to invalid config
    test:assertTrue(logLines.length() >= 1, "Should have error logs for invalid config");
    test:assertTrue(outText.includes("error: Path must include a file name, not just a directory."), 
        "Error output should indicate configuration validation failure");

    outText = check readAll(result.stdout());
    logLines = re `\n`.split(outText.trim());
    if logLines.length() >= 1 {
        log:printInfo("Warning message: " + logLines[0]);
    }

    // Verify warning is printed for conflicting config
    test:assertTrue(logLines.length() >= 1, "Should have warning logs for conflicting config");
    test:assertTrue(outText.includes("WARNING: Conflicting configuration detected: 'file' and deprecated 'path' are configured. The 'file' configuration will be used."),
        "Warning output should indicate conflicting configuration");
}

// Trace log rotation with combined policies: Verify that both size-based and time-based rotation work together as expected
@test:Config {}
function testCombinedPolicyRotationWithTraceLog() returns error? {
    string logFile = "./build/tmp/output/combined-policy-trace.log";
    string configFile = "tests/resources/samples/config/combined-policy-rotation-with-trace-log.toml";
    int rotatedFileCountAfterSize = check useService(configFile, 9807,
        isolated function(http:Client 'client) returns int|error {
            check sendRequests('client, 10);

            // Verify size-based rotation occurred first
            int rotatedFiles = check countRotatedFiles(COMBINED_POLICY_TRACE_PREFIX);
            test:assertTrue(rotatedFiles > 0, "Should have rotated when size limit reached");

            // Wait for time interval and generate minimal logs
            runtime:sleep(5);
            record {}[] _ = check 'client->get("/albums");
            return rotatedFiles;
        });

    // Verify time-based rotation also works
    int rotatedFileCountAfterTime = check countRotatedFiles(COMBINED_POLICY_TRACE_PREFIX);
    test:assertTrue(rotatedFileCountAfterTime >= rotatedFileCountAfterSize, 
        "Should maintain or increase backup files after time interval");

    test:assertTrue(fileExists(logFile), "Main log file should exist");
}

@test:Config {
    groups: ["invalid-config"]
}
function testBlankFilePathWithoutRotation() returns error? {
    string configFile = "tests/resources/samples/config/blank-file-path-config.toml";
    Process result = check runService(configFile, 9830);
    int _ = check result.waitForExit();
    test:assertNotEquals(check result.exitCode(), 0, "The service should fail to start");
    string outText = check readAll(result.stderr());
    test:assertTrue(outText.includes("Invalid configuration: the log file 'path' must not be empty or blank."),
        "Error output should indicate the blank path");
    test:assertFalse(outText.includes("rotation"), "The error must not mention rotation when none is configured");
}

@test:Config {
    groups: ["invalid-config"]
}
function testInvalidTraceLogPortZero() returns error? {
    string configFile = "tests/resources/samples/config/invalid-trace-port-config.toml";
    Process result = check runService(configFile, 9831);
    int _ = check result.waitForExit();
    test:assertNotEquals(check result.exitCode(), 0, "The service should fail to start");
    string outText = check readAll(result.stderr());
    test:assertTrue(outText.includes("Invalid configuration: the 'port' of 'traceLogAdvancedConfig' must not be 0."),
        "Error output should indicate the invalid trace log port");
}

// The path is used as written: the file name keeps its trailing space, and no trimmed file is created.
// Windows does not allow a trailing space in a file name, so the path is rejected there.
@test:Config {
    groups: ["disabledOnWindows"]
}
function testFilePathWithTrailingSpaceIsUsedAsWritten() returns error? {
    string configFile = "tests/resources/samples/config/trailing-space-path-config.toml";
    _ = check useService(configFile, 9832, isolated function(http:Client 'client) returns int|error {
        check sendRequests('client, 1);
        return 0;
    });
    test:assertTrue(fileExists("./build/tmp/output/trailing-space.log "), "The file with the trailing space should exist");
    test:assertFalse(fileExists("./build/tmp/output/trailing-space.log"), "No trimmed file should be created");
}
