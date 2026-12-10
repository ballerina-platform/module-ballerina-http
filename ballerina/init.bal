// Copyright (c) 2021 WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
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

import ballerina/file;
import ballerina/jballerina.java;
import ballerina/log;
import ballerina/io;

function init() returns error? {
    setModule();
    externSetMaxBackPressureStallTime(maxBackPressureStallTime);
    externSetFailedBodyReleaseDelay(failedBodyReleaseDelay);
    LogFileConfig? traceFileConfig = traceLogAdvancedConfig.file;
    check validateTraceSocketConfig(traceLogAdvancedConfig);
    check validateFileOrPath(traceFileConfig, traceLogAdvancedConfig.path);
    check validateFileOrPath(accessLogConfig.file, accessLogConfig.path);
    _ = check getInstance(traceLogConsole, traceLogAdvancedConfig, accessLogConfig);
}

isolated function validateTraceSocketConfig(TraceLogAdvancedConfiguration config) returns Error? {
    if config.port == 0 {
        return error Error("Invalid configuration: the 'port' of 'traceLogAdvancedConfig' must not be 0.");
    }
}

isolated function validateFileOrPath(LogFileConfig? fileConfig, string? path) returns Error? {
    if fileConfig is LogFileConfig {
        if path is string {
            io:fprintln(io:stdout, "WARNING: Conflicting configuration detected: 'file' and deprecated 'path' are configured. The 'file' configuration will be used.");
        }
        check validateLogFileConfig(fileConfig);
    } else if path is string {
        check validateFilePath(path);
    }
}

isolated function validateLogFileConfig(LogFileConfig config) returns Error? {
    check validateFilePath(config.path);
    if config.rotation is log:RotationConfig {
        check validateRotationConfig(<log:RotationConfig>config.rotation);
    }
}

isolated function validateRotationConfig(log:RotationConfig config) returns Error? {
    log:RotationPolicy policy = config.policy;
    int maxFileSize = config.maxFileSize;
    int maxAge = config.maxAge;
    int maxBackupFiles = config.maxBackupFiles;

    // Validate parameters based on policy
    if (policy == log:SIZE_BASED || policy == log:BOTH) && maxFileSize <= 0 {
        return error Error(string `Invalid rotation configuration: maxFileSize must be positive, got: ${maxFileSize}`);
    }

    if (policy == log:TIME_BASED || policy == log:BOTH) && maxAge <= 0 {
        return error Error(string `Invalid rotation configuration: maxAge must be positive, got: ${maxAge}`);
    }

    if maxBackupFiles < 0 {
        return error Error(string `Invalid rotation configuration: maxBackupFiles cannot be negative, got: ${maxBackupFiles}`);
    }
}

isolated function validateFilePath(string path) returns Error? {
    // The path is validated exactly as it is opened (no trimming), as the specification says the path is used as written.
    if path.trim().length() == 0 {
        return error Error("Invalid configuration: the log file 'path' must not be empty or blank.");
    }
    boolean|file:Error isDirectory = file:test(path, file:IS_DIR);
    if isDirectory is file:Error {
        return error Error("Invalid path: " + isDirectory.message());
    }
    string|error fileName = file:basename(path);
    if fileName is error {
        return error Error("Invalid path: " + fileName.message());
    }
    // Ensure the basename is not empty (a name made of spaces is a valid literal name)
    if fileName.length() == 0 || isDirectory is true {
        return error Error("Path must include a file name, not just a directory.");
    }
}

function setModule() = @java:Method {
    'class: "io.ballerina.stdlib.http.api.nativeimpl.ModuleUtils"
} external;
