// Copyright (c) 2026 WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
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

import ballerina/jballerina.java;

# How long, in seconds, the data that a message received before its body failed is kept if nothing has read it.
#
# A message body can fail part-way, for example when the remote endpoint closes the connection, an idle timeout
# fires, an HTTP/2 stream is reset, or a client disconnects while sending a request. The data that had already
# arrived is held in pooled direct memory until it is read. A payload read as a whole (for example by binding to
# `json`, `xml`, `string` or `byte[]`) is always released when its read fails, and so is the request of a service
# that waits for the whole payload. This setting covers a body that nobody reads, such as a response that is ignored
# or a stream that is abandoned after a failure. Their data stays in memory, and enough of them can use up the direct
# memory of the process.
#
# - A negative value, the default, never releases it. What arrived before the failure can always be read, but a body
# that is never read keeps its memory.
# - `0` releases it when the failure is reported. This frees the memory at once, but a reader of a stream gets the
# failure instead of the data that had arrived before it. A proxy that relays a response whose body fails before
# the proxy starts writing it sends a response without a body and with the status `500`, and not a broken stream.
# - A positive value releases it that many seconds after the failure. A reader that reads within that time still sees
# all the data, and one that comes later gets the failure instead. Each body is released that many seconds after
# its own failure, so earlier bodies are freed while a burst continues; the direct memory is used up only if the data
# retained in that window exceeds its capacity. A reader that starts on the body before the release is due keeps all
# of its data. A value that is too short has the effects of `0` for slow readers.
#
# For a service or client that ignores responses on error paths, or that sees bursts of failing calls, `0` is the
# setting that keeps the memory flat under load.
#
# Set it under `[ballerina.http]` in `Config.toml`, or with `-Cballerina.http.failedBodyReleaseDelay=<seconds>`.
configurable decimal failedBodyReleaseDelay = -1;

isolated function externSetFailedBodyReleaseDelay(decimal failedBodyReleaseDelay) = @java:Method {
    'class: "io.ballerina.stdlib.http.api.nativeimpl.ExternFailedBodyConfig",
    name: "setFailedBodyReleaseDelay"
} external;
