# Change Log

This file contains all the notable changes done to the Ballerina HTTP package through the releases.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added

- [Add a total timeout for a client call, with the `callTimeout` client configuration and `Client.withDeadline()` to set it per call. It covers waiting for a connection, connecting, writing the request and reading the whole response, including the body read after the `http:Response` is returned, and the retries and redirects of a call share it. When it runs out, the HTTP/1.1 connection is closed and dropped from the pool, or the HTTP/2 stream is reset with `CANCEL`, and the call fails with the new `http:CallTimeoutError`](https://github.com/ballerina-platform/ballerina-library/issues/9438)
- [Add `Client.cancel()`, which aborts a request started by `submit` by closing its HTTP/1.1 connection or resetting its HTTP/2 stream, and fails the call with the new `http:CallCancelledError`, which the circuit breaker does not count as a failure of the remote endpoint](https://github.com/ballerina-platform/ballerina-library/issues/9438)
- [Add support for binding XML payloads to record types, arrays of records and unions of records in the services and the clients, and for serializing record payloads as XML when the media type is XML, using the `ballerina/data.xmldata` package](https://github.com/ballerina-platform/ballerina-library/issues/9527)
- [Add the `failedBodyReleaseDelay` configurable, which releases the data of a failed response or request body that nobody reads; by default (`-1`) it is not released](https://github.com/ballerina-platform/ballerina-library/issues/9959)

### Fixed

- [Fail a request sent by `submit` with the error when no connection can be taken from the pool, such as after `poolConfig.waitTime` on an exhausted pool, instead of never completing it](https://github.com/ballerina-platform/ballerina-library/issues/9438)
- [Fix the load balance and failover clients accepting an empty `targets` and then failing the first call, and ignoring `proxy`](https://github.com/ballerina-platform/ballerina-library/issues/9605)
- [Fix the retry client sending an empty body when its request body stream fails, and streamed request bodies and multipart byte-stream parts being sent empty when a request is resent, or sent to another target by the load balance, failover and redirect clients](https://github.com/ballerina-platform/ballerina-library/issues/9603)
- [Fix a negative retry `count` being accepted, which failed every request without sending it, by returning a `ClientError` when the client is created](https://github.com/ballerina-platform/ballerina-library/issues/9609)
- [Fix a caller-set `Host` header and the absence of a request body being lost when the load balance or failover client sends a request to the next target](https://github.com/ballerina-platform/ballerina-library/issues/9603)
- [Fix the retry client waiting once more after the last failed attempt](https://github.com/ballerina-platform/ballerina-library/issues/9609)
- [Fix a circuit breaker with a `bucketSize` of zero or less panicking instead of returning a `ClientError`](https://github.com/ballerina-platform/ballerina-library/issues/9611)
- [Fix `http1Settings` being ignored unless the listener's `httpVersion` is `HTTP_1_1`, and TLS listeners skipping the common listener settings](https://github.com/ballerina-platform/ballerina-library/issues/9544)
- [Fix `secureSocket.certValidation` failing the listener and client initialization with a `ClassCastException`](https://github.com/ballerina-platform/ballerina-library/issues/9546)
- [Fix a TLS listener with `shareSession: false` failing every handshake](https://github.com/ballerina-platform/ballerina-library/issues/9547)
- [Fix a listener port outside 1 to 65535 being accepted, and `gracefulStop()` ignoring the configured `gracefulStopTimeout` after an `immediateStop()`](https://github.com/ballerina-platform/ballerina-library/issues/9548)
- [Fix a second listener that fails to bind a port that is already in use taking over the requests of the listener running on it](https://github.com/ballerina-platform/ballerina-library/issues/9550)
- [Fix the listener setting the process-wide `jdk.tls.namedGroups` system property; when that property is unset, the default named groups are now applied to every TLS listener and client, per SSL context on OpenSSL and per connection on other engines](https://github.com/ballerina-platform/ballerina-library/issues/9551)
- [Fix a `gracefulStop()` or `immediateStop()` that runs while the listener is binding its port leaving the port open, and a listener or connector start leaking resources or panicking when the bind fails early](https://github.com/ballerina-platform/ballerina-library/issues/9550)
- [Fix `maxPipelinedRequests` allowing one request more than configured, and the HTTP/2 listener settings being accepted with values that cannot work](https://github.com/ballerina-platform/ballerina-library/issues/9552)
- [Fix the client and the listener not releasing the body buffers already received when a message fails part-way, such as a backend closing the connection mid-response or a client disconnecting mid-request, while the payload is read as a whole (for example by binding to `json`), which could pin the direct memory until a restart, report a response body that cannot be decoded, such as one with a malformed chunk, as a failed body and no longer as a complete, truncated one, and release the data of a failed body that nobody reads when `failedBodyReleaseDelay` is set](https://github.com/ballerina-platform/ballerina-library/issues/9959)

### Changed

- [A `map<anydata>` or a record payload (including the body of an `http:StatusCodeResponse` and of an error relayed from a backend) of a response or a request with an XML media type, such as `application/xml`, is now serialized as XML instead of JSON. A payload which cannot be represented as XML, such as a map with a key that is not a valid XML name, now results in a `500` response](https://github.com/ballerina-platform/ballerina-library/issues/9527)
- [Fail the listener initialization with a `ListenerError` for a `secureSocket.certValidation` that cannot work: `OCSP_STAPLING` on a listener, and `OCSP_CRL` without `mutualSsl` or on an `HTTP_2_0` listener](https://github.com/ballerina-platform/ballerina-library/issues/9546)
- [Document which phase of a call the `timeout`, `socketConfig.connectTimeOut`, `poolConfig.waitTime` and `callTimeout` cover, and state that `timeout` is an inactivity timeout that every read and write restarts](https://github.com/ballerina-platform/ballerina-library/issues/9438)
- [Rewrite the HTTP specification as a normative contract, following the library specification guide. The previous statements that path parameter conversion failures return `500`, that `@http:Payload` media types are validated at runtime, and that the client `timeout` defaults to `60` and caching is opt-in, are corrected](https://github.com/ballerina-platform/module-ballerina-http/pull/2768)
- [Document the retry behaviour of the HTTP client in the specification and the `RetryConfig` API docs](https://github.com/ballerina-platform/module-ballerina-http/pull/2766)

## [2.18.3] - 2026-11-23

### Fixed

- [Fix the access log writing `-` for the custom header (`http_<header-name>`) attributes of a listener's entry, even when the request has the header, and logging only the first value of a header that is sent more than once](https://github.com/ballerina-platform/ballerina-library/issues/9613)

## [2.18.2] - 2026-11-05

### Fixed

- [Fix a path parameter being percent-decoded twice, and `+` in a path segment being bound as a space; the value is now decoded once and `+` stays `+`](https://github.com/ballerina-platform/ballerina-library/issues/9559)
- [Fix a malformed percent-escape in a path parameter returning a `500` with Java exception text, or binding the trailing `%` literally; it now returns a `400`](https://github.com/ballerina-platform/ballerina-library/issues/9568)
- [Fix a malformed percent-escape in a query value that is bound to a query parameter returning a `500` with Java exception text; it now returns a `400`](https://github.com/ballerina-platform/ballerina-library/issues/9573)
- [Fix the request target being split at every `?`, which cut a query value that contains `?`; it is now split at the first `?` only](https://github.com/ballerina-platform/ballerina-library/issues/9561)
- [Fix a rest parameter not matching zero segments, so `GET /files` and `GET /files/` now select a `files/[string... path]` resource with an empty `path`](https://github.com/ballerina-platform/ballerina-library/issues/9560)
- [Reject a percent-escape that decodes to invalid UTF-8, such as `%FF` or `%C0%AE`, in a path parameter, or in a query value that is bound to a query parameter, with a `400`, instead of binding the replacement character `U+FFFD`](https://github.com/ballerina-platform/ballerina-library/issues/9568)
- [Decode query parameter names, and value-less query keys, like the values, so `?fl%61g=true` binds `flag`; a name with a malformed escape is left as it is, and only the values of the declared query parameters have to be well-formed](https://github.com/ballerina-platform/ballerina-library/issues/9573)
- [Decode `application/x-www-form-urlencoded` payloads bound to `map<string>` with the same strict decoder, so a malformed escape (such as `a=100%`) or an escape that decodes to invalid UTF-8 fails the binding with a clean message instead of the JDK exception text or a replacement character](https://github.com/ballerina-platform/ballerina-library/issues/9573)
- [Fix a `boolean` path, query or header parameter binding `false` for any value other than `true`, such as `yes`; the value is now parsed strictly and any other value returns a `400`](https://github.com/ballerina-platform/ballerina-library/issues/9562)
- [Serve the embedded OpenAPI definition when the listener port cannot be resolved at compile time](https://github.com/ballerina-platform/ballerina-library/issues/9436)
- [Apply the service auth to the generated OpenAPI and Swagger UI resources, so requests to them now require valid credentials when the service configures `auth`](https://github.com/ballerina-platform/ballerina-library/issues/9432)
- [Fix HTTP/2 client requests hanging forever once a connection reaches `maxActiveStreamsPerConnection`, the client opening a new connection for most requests after a connection was exhausted, a connection taking more streams than `maxActiveStreamsPerConnection` after the server pushed responses on it, requests waiting for a new connection being released by an unrelated connection attempt on the route, a connection no longer being used once the server refused to open a stream on it, an unexpected event on a connection being opened failing the requests waiting for it, and a connection opened by a request that stopped waiting ending the wait for the connection still being opened](https://github.com/ballerina-platform/ballerina-library/issues/9233)
- [Fix a passthrough response being held back until a timeout when the backend responds before the request body has been fully forwarded](https://github.com/ballerina-platform/ballerina-library/issues/9238)
- [Fix the HTTP/1.1 and HTTP/2 clients forwarding a request body that failed part-way, such as an aborted upload in passthrough or a chunk that fails to be written, as a complete but truncated request, instead of closing the connection or resetting the stream](https://github.com/ballerina-platform/ballerina-library/issues/9243)
- [Fix the HTTP/2 client ignoring a stream reset or connection closure that arrives after it finishes sending a request whose response has already started, which left the response body waiting until a timeout](https://github.com/ballerina-platform/ballerina-library/issues/9244)
- [Fix HTTP/2 passthrough leaving reads suspended on the inbound connection after a request completed, so the next request on that connection was not read until the idle timeout](https://github.com/ballerina-platform/ballerina-library/issues/9241)
- [Fix an HTTP/2 listener's passthrough response leaving reads on the backend connection suspended after the response stream finished, or after a writability check raced with a resume, and back pressure no longer pausing a writer after its stream or connection had turned writable again while no writer was paused](https://github.com/ballerina-platform/ballerina-library/issues/9290)
- [Fix the HTTP/2 client and listener never raising the connection-level receive window, so `http2InitialWindowSize` could not lift throughput above one 64 KB window per round trip on a connection](https://github.com/ballerina-platform/ballerina-library/issues/9242)
- [Fix the SSE client reading events far slower than the same payload as a plain response, by reading the body in chunks instead of one byte at a time and parsing fields without regular expressions, and fix it merging or holding back events that end with a mix of line breaks, such as `\n\r\n`, dropping the line breaks between the `data` lines of an event, and returning an event with no fields for extra blank lines, and fix an SSE response dropping the bytes after its last event and leaking a buffer](https://github.com/ballerina-platform/ballerina-library/issues/9245)
- [Fix a passthrough service leaking the backend's response buffers when its caller disconnects before the response body has been fully written](https://github.com/ballerina-platform/ballerina-library/issues/9317)
- [Fix the HTTP/1.1 client reusing a connection left in the middle of a request when the backend responds before the request body is fully sent, which failed the next request on that connection](https://github.com/ballerina-platform/ballerina-library/issues/9318)
- [Fix the HTTP/2 client's payload getters, such as `getBinaryPayload()`, hanging instead of returning the idle-timeout error when the response body stalls for longer than the client's `timeout`](https://github.com/ballerina-platform/ballerina-library/issues/9350)
- [Fix a service response, or a client request, whose byte stream or byte channel fails part-way never ending, so the peer waited until a timeout; a service response that fails before anything was sent now gets a `500` without the response's own headers, otherwise the HTTP/1.1 connection is closed or the HTTP/2 stream reset, and the failure is logged](https://github.com/ballerina-platform/ballerina-library/issues/9349)
- [Fix an SSE response ending as complete when the `next()` of its event stream panics, instead of being aborted with the panic logged](https://github.com/ballerina-platform/ballerina-library/issues/9502)
- [Fix a streamed body read ending at an empty HTTP/2 DATA frame that does not end the stream, as if the body had ended](https://github.com/ballerina-platform/ballerina-library/issues/9267)

### Changed

- [Behaviour change with the zero-segment rest match: when a literal segment has a rest resource below it, that resource now takes the request that ends at the segment, ahead of a path-parameter sibling or a rest resource higher up. With `get [string id]` and `get foo/[string... s]`, `GET /foo` now selects the rest resource instead of binding `id` to `foo`; with a root `default [string... s]` and `default foo/[string... s]`, `/foo` selects the latter; with `users/[string... all]` and `users/[string id]/[string... rest]`, `/users/5` selects the latter](https://github.com/ballerina-platform/ballerina-library/issues/9560)
- [Fail the HTTP/2 client requests waiting for a new connection with that connection attempt's error, instead of each request opening its own connection after the attempt fails](https://github.com/ballerina-platform/ballerina-library/issues/9233)
- [Reset an HTTP/2 client stream with `CANCEL` instead of `STREAM_CLOSED` when the client gives up on it, that is on an idle timeout or when its request body fails part-way, as RFC 9113 defines `STREAM_CLOSED` for a frame received on a half-closed stream](https://github.com/ballerina-platform/ballerina-library/issues/9244)
- [Abort a passthrough response whose backend body fails part-way, by closing the HTTP/1.1 connection or resetting the HTTP/2 stream, instead of ending the truncated body as if it were complete](https://github.com/ballerina-platform/ballerina-library/issues/9349)
- [Return an error from `getByteStream(arraySize)` for a non-positive `arraySize`, instead of an endless stream of empty arrays or a failure on the first read](https://github.com/ballerina-platform/ballerina-library/issues/9267)

## [2.18.1] - 2026-10-16

### Changed
- [[#9301] Regroup standard library packages under new Area categories](https://github.com/ballerina-platform/ballerina-library/issues/9301)

## [2.18.0] - 2026-10-09

### Added

- Add `http2MaxActiveStreams` config field in the listener configuration to control the maximum number of concurrent HTTP/2 streams per connection
- [Add SOCKS4 and SOCKS5 proxy support for the HTTP client](https://github.com/ballerina-platform/ballerina-library/issues/8810)

### Changed

- Make the `protocol` field of `http:ProxyConfig` optional instead of defaultable, so that a mapping value without `protocol` remains assignable to `http:ProxyConfig`. This restores the spread operator usage in generated connectors that broke when the field was introduced for SOCKS support
- Mark the `proxy` field of `http:ClientHttp1Settings` as `@deprecated`, since the top-level `proxy` field supersedes it and applies to all the HTTP versions
- Update Netty version to 4.2.18.Final and Netty tcnative version to 2.0.84.Final
- Configure endpoint identification explicitly on client SSL contexts, so `verifyHostName` stays authoritative over Netty 4.2's new host name verification default
- Replace the `netty-codec` dependency with `netty-codec-base` and `netty-codec-compression`, and add `netty-handler-ssl-ocsp` (with `netty-resolver-dns` and `netty-codec-dns`), following the Netty 4.2 module split
- Drop the `jboss-marshalling` and `protobuf-java` dependencies, which are no longer reachable now that the marshalling and protobuf codecs ship as separate Netty modules
- Bound the wait for an inbound response body by the configured client `timeout`, with a short grace period, instead of a fixed five minutes
- An HTTP/2 response that fails before any of its body arrives, for example on a reset or an idle timeout, now results in an error when its payload is read, instead of an empty payload

### Fixed

- [Fix an HTTP/2 client response body that cannot be decoded, such as a malformed gzip body, leaving the read blocked or returning an empty payload instead of an error](https://github.com/ballerina-platform/ballerina-library/issues/9191)
- Report the failure that ended a client response early, such as a body that could not be decoded, instead of reporting it as the remote host closing the connection or as the stream error it caused, so that the same malformed body reads the same way over HTTP/1.1 and HTTP/2
- [Fix the HTTP client reporting a response over `maxEntityBodySize` as the remote host closing the connection when three or more body chunks were buffered](https://github.com/ballerina-platform/ballerina-library/issues/9206)
- [Fix the HTTP client applying `maxEntityBodySize` to the total of all the responses received on a reused connection instead of to each response](https://github.com/ballerina-platform/ballerina-library/issues/9207)
- [Fix the HTTP listener applying `maxEntityBodySize` to the total of all the requests received on a keep-alive connection instead of to each request](https://github.com/ballerina-platform/ballerina-library/issues/9208)
- [Fix the idle timeout firing on a message whose body is still arriving when `maxEntityBodySize` is set](https://github.com/ballerina-platform/ballerina-library/issues/9209)
- Fix a malformed message, or a request with `Expect: 100-continue`, waiting until the idle timeout when `maxEntityBodySize` is set, and the listener closing a request that times out mid-body without a `408` response when the limit is set
- Fix the HTTP client rejecting a response to a `HEAD` request, or a `1xx`, `204` or `304` response, whose `Content-Length` header is over `maxEntityBodySize`, although such a response carries no body
- Fix the HTTP client waiting forever for a response whose `Content-Length` header is not a number, instead of returning an `http:ReadingInboundResponseHeadersError`

## [2.17.0] - 2026-08-04

### Changed
- [[#9132] Updated Keywords and Reformat README for Connector Store Discoverability](https://github.com/ballerina-platform/ballerina-library/issues/9132)

### Fixed

- [Fix h2c connection eviction returning upgraded channel to pool](https://github.com/ballerina-platform/ballerina-library/issues/8780)
- [Address `CVE-2026-42583`, `CVE-2026-42584`, `CVE-2026-42587`, `CVE-2026-41417`, `CVE-2026-42580`, `CVE-2026-42581`, `CVE-2026-42585` and `CVE-2026-42578` Netty vulnerabilities](https://github.com/ballerina-platform/ballerina-library/issues/8785)
- [Update Netty version to 4.1.136.Final and Netty tcnative version to 2.0.79.Final](https://github.com/ballerina-platform/ballerina-library/issues/8924)
- [Fix compiler validations getting skipped for service classes with multiple type qualifiers](https://github.com/ballerina-platform/ballerina-library/issues/5085)
- [Fix WebSocket close handshake failing on a valid RFC 6455 simultaneous close](https://github.com/ballerina-platform/ballerina-library/issues/9031)
- [Fix large streamed message being truncated when the application consumes it more slowly than the socket idle timeout](https://github.com/ballerina-platform/ballerina-library/issues/9033)
- [Update Netty version to 4.1.137.Final and Netty tcnative version to 2.0.83.Final](https://github.com/ballerina-platform/ballerina-library/issues/9093)
- Fix an HTTP/2 server deadlock between a parked response writer and the event loop failing its queued writes

## [2.16.2] - 2026-04-29

### Fixed

- [Fix Virtual Thread Pinning Due to Synchronized Block](https://github.com/ballerina-platform/ballerina-library/issues/8772)
- [Address `CVE-2026-5588` Vulnerability](https://github.com/ballerina-platform/ballerina-library/issues/8774)

## [2.16.1] - 2026-04-07

### Fixed

- [Address `CVE-2026-33870` and `CVE-2026-33871` Netty vulnerability in Standard Libraries](https://github.com/ballerina-platform/ballerina-library/issues/8738)

## [2.16.0] - 2026-03-13

### Fixed

- [Fix typo in protobuf groupId](https://github.com/ballerina-platform/ballerina-library/issues/8704)

### Added

- [Add support for trace log rotation](https://github.com/ballerina-platform/ballerina-library/issues/8710)
- [Add support for access log rotation](https://github.com/ballerina-platform/ballerina-library/issues/8667)

## [2.15.3] - 2026-01-09

### Fixed

- [Fix server crash issue when incorrect credentials](https://github.com/ballerina-platform/ballerina-library/issues/8485)
- [Address `CVE-2025-67735`, `CVE-2025-12183` and `CVE-2025-66566` security vulnerabilities](https://github.com/ballerina-platform/ballerina-library/issues/8538)

## [2.15.2] - 2025-11-20

### Fixed

- [Fix data-binding failures for empty content](https://github.com/ballerina-platform/ballerina-library/issues/8475)

## [2.15.1] - 2025-11-16

### Fixed

- [Fix build failure for non-http services with `--export-openapi` build option](https://github.com/ballerina-platform/ballerina-library/issues/8460)

## [2.15.0] - 2025-11-06

### Fixed

- [Fix IDLE connection eviction issues with HTTP/2 connections](https://github.com/ballerina-platform/ballerina-library/issues/8129)
- [Address `CVE-2025-55163` Netty vulnerability](https://github.com/ballerina-platform/ballerina-library/issues/8174)
- [Prevent auth headers in redirected requests when disallowed](https://github.com/ballerina-platform/ballerina-library/issues/8216)
- [Address `CVE-2025-58056` and `CVE-2025-58057` security vulnerabilities in Netty](https://github.com/ballerina-platform/ballerina-library/issues/8214)
- [Migrate compiler plugin task for OpenAPI spec generation from `openapi` tool to the `http` module](https://github.com/ballerina-platform/ballerina-library/issues/8237)
- [Fix hanging issue when load testing with relatively larger payload](https://github.com/ballerina-platform/ballerina-library/issues/8271)

### Added

- [Add support for dispatching URLs with special characters to the associated resource signature with special characters](https://github.com/ballerina-platform/ballerina-library/issues/4154)
- [Implement static analysis rule to analyze server-side requests that are vulnerable to traversing attacks](https://github.com/ballerina-platform/ballerina-library/issues/8175)
- [Implement static analysis rule to analyze unsecure HTTP redirections](https://github.com/ballerina-platform/ballerina-library/issues/8254)

## [2.14.2] - 2025-06-23

### Fixed

- [Fix Library/Connector API doc issues in BI editor](https://github.com/ballerina-platform/ballerina-library/issues/7736)

## [2.14.1] - 2025-04-21

### Fixed

- [Fix inconsistencies in the `Set-Cookie` parser method](https://github.com/ballerina-platform/ballerina-library/issues/7807)

## [2.13.4] - 2025-03-05

### Changed

- [Move SSL context creation to the client initialization](https://github.com/ballerina-platform/ballerina-library/issues/1798)
- [Update netty tcnative version](https://github.com/ballerina-platform/ballerina-library/issues/7650)
- [Supporting X25519MLKEM768 key encapsulation for TLS 1.3](https://github.com/ballerina-platform/ballerina-library/issues/7650)
- [Update bouncy castle version to `1.80`](https://github.com/ballerina-platform/ballerina-library/issues/7683)

### Fixed

- [Add TLSv1.3 supported cipher suites to the default configuration](https://github.com/ballerina-platform/ballerina-library/issues/7658)

### Added

- [Add an API to convert response object to status response record](https://github.com/ballerina-platform/ballerina-library/issues/7667)
- [Add default HTTP listener](https://github.com/ballerina-platform/ballerina-library/issues/7514)

## [2.13.3] - 2025-02-20

### Added

- [Add idle based eviction for HTTP/2 connections](https://github.com/ballerina-platform/ballerina-library/issues/7309)

## [2.13.2] - 2025-02-14

### Changed

- [Downgrade netty tcnative version](https://github.com/ballerina-platform/ballerina-library/issues/7584)

## [2.13.1] - 2025-02-11

### Fixed

- [Address Netty security vulnerabilities: `CVE-2025-24970` and `CVE-2025-25193`](https://github.com/ballerina-platform/ballerina-library/issues/7571)

## [2.13.0] - 2025-02-07

### Added

- [Add `anydata` support for `setPayload` methods in the request and response objects](https://github.com/ballerina-platform/ballerina-library/issues/6954)
- [Improve `@http:Query` annotation to overwrite the query parameter name in client](https://github.com/ballerina-platform/ballerina-library/issues/6983)
- [Improve `@http:Query` annotation to overwrite the query parameter name in service](https://github.com/ballerina-platform/ballerina-library/issues/7006)
- [Add header name mapping support in record fields](https://github.com/ballerina-platform/ballerina-library/issues/7018)
- [Introduce util functions to convert query and header record with the `http:Query` and the `http:Header` annotations](https://github.com/ballerina-platform/ballerina-library/issues/7019)
- [Migrate client and service data binding lang utils usage into data.jsondata module utils `toJson` and `parserAsType`](https://github.com/ballerina-platform/ballerina-library/issues/6747)
- [Add static code rules](https://github.com/ballerina-platform/ballerina-library/issues/7283)
- [Add relax data binding support for service and client data binding](https://github.com/ballerina-platform/ballerina-library/issues/7366)
- [Add support for configuring server name to be used in the SSL SNI extension](https://github.com/ballerina-platform/ballerina-library/issues/7435)

### Fixed

- [Address CVE-2024-7254 vulnerability](https://github.com/ballerina-platform/ballerina-library/issues/7013)
- [Fix duplicating `Content-Type` header via the `addHeader` method](https://github.com/ballerina-platform/ballerina-library/issues/7268)
- [Update netty version](https://github.com/ballerina-platform/ballerina-library/issues/7358)
- [Fix the issue of not being able to configure only server name in the secureSocket config](https://github.com/ballerina-platform/ballerina-library/issues/7443)
- [Fix rest path parameter generation with decoded path segments](https://github.com/ballerina-platform/ballerina-library/issues/7430)

## [2.12.0] - 2024-08-20

### Added
- [Add support for Server-Sent Events](https://github.com/ballerina-platform/ballerina-library/issues/6687)
- [Introduce default status code response record](https://github.com/ballerina-platform/ballerina-library/issues/6491)
- [Add connection eviction feature to handle connections that receive GO_AWAY from the client](https://github.com/ballerina-platform/ballerina-library/issues/6734)
- [Enhance the configurability of Ballerina access logging by introducing multiple configuration options.](https://github.com/ballerina-platform/ballerina-library/issues/6111)
- [Introduce HTTP service contract object type](https://github.com/ballerina-platform/ballerina-library/issues/6378)
- [Add default HTTP listener](https://github.com/ballerina-platform/ballerina-library/issues/7514)

### Fixed

- [Fix number format exception with decimal values for cache configuration](https://github.com/ballerina-platform/ballerina-library/issues/6765)
- [Fix cookie path resolution logic](https://github.com/ballerina-platform/ballerina-library/issues/6788)

## [2.11.2] - 2024-06-14

### Added

- [Generate and host SwaggerUI for the generated OpenAPI specification as a built-in resource](https://github.com/ballerina-platform/ballerina-library/issues/6622)

### Fixed

- [Remove the resource level annotation restrictions](https://github.com/ballerina-platform/ballerina-library/issues/5831)

## [2.11.1] - 2024-05-29

### Fixed

- [Fix caching behaviour with client execute method](https://github.com/ballerina-platform/ballerina-library/issues/6570)

## [2.11.0] - 2024-05-03

### Added

- [Add status code response binding support for the HTTP client](https://github.com/ballerina-platform/ballerina-library/issues/6100)
- [Add response binding support for types union with `http:Response`](https://github.com/ballerina-platform/ballerina-library/issues/6416)
- [Supporting X25519Kyber768 key encapsulation for TLS 1.3](https://github.com/ballerina-platform/ballerina-library/issues/6200)

### Fixed

- [Address CVE-2024-29025 netty's vulnerability](https://github.com/ballerina-platform/ballerina-library/issues/6242)
- [Fix interceptor pipeline getting exited when there is a `nil` return](https://github.com/ballerina-platform/ballerina-library/issues/6278)
- [Fix response binding error for `anydata` type](https://github.com/ballerina-platform/ballerina-library/issues/6414)

## [2.10.12] - 2024-03-21

### Fixed

- [Fix the inconsistency in overwriting identical cookies](https://github.com/ballerina-platform/ballerina-library/issues/6194)

## [2.10.11] - 2024-03-13

### Changed

- [Update Host header only when a value is intentionally provided](https://github.com/ballerina-platform/ballerina-library/issues/6149)

## [2.10.8] - 2024-03-05

### Added

- [Make the `Host` header overridable](https://github.com/ballerina-platform/ballerina-library/issues/6133)

## [2.10.7] - 2024-02-14

### Fixed
- [Fix connection getting closed by stale eviction task after it has been closed by the server](https://github.com/ballerina-platform/ballerina-library/issues/6050)

## [2.10.6] - 2024-02-01

### Added
- [Expose HTTP connection eviction configurations in the client level](https://github.com/ballerina-platform/ballerina-library/issues/5951)
- [Handle GO_AWAY received HTTP/2 clients gracefully](https://github.com/ballerina-platform/ballerina-library/issues/4806)

### Fixed
- [Remove unused import from Http2StateUtil](https://github.com/ballerina-platform/ballerina-library/issues/5966)
- [Fix client getting hanged when server closes connection in the ALPN handshake](https://github.com/ballerina-platform/ballerina-library/issues/6003)
- [Fix client getting hanged when multiple requests are sent which exceed `maxHeaderSize`](https://github.com/ballerina-platform/ballerina-library/issues/6000)
- [Fix inconsistencies with error logging](https://github.com/ballerina-platform/ballerina-library/issues/5877)

## [2.10.5] - 2023-12-06

### Fixed
- [Fix `IndexOutOfBoundsException` when decoding jwt header](https://github.com/ballerina-platform/ballerina-library/issues/5856)
- [Fix HTTP/2 upgrade client hanging when server closes the connection abruptly](https://github.com/ballerina-platform/ballerina-library/issues/5955)

## [2.10.4] - 2023-11-17

### Fixed
- [Fix URL encoded form data binding with encoded `&` and `=` characters](https://github.com/ballerina-platform/ballerina-standard-library/issues/5068)
- [Fix client not honouring server-initiated connection closures](https://github.com/ballerina-platform/ballerina-library/issues/5793)

### Changed
- [Make some of the Java classes proper utility classes](https://github.com/ballerina-platform/ballerina-standard-library/issues/4923)

## [2.10.3] - 2023-10-13

### Fixed
- [Address CVE-2023-4586 netty Vulnerability](https://github.com/ballerina-platform/ballerina-standard-library/issues/4908)

## [2.10.2] - 2023-10-09

### Fixed

- [Fix HTTP2 mTLS issue when certs and keys are provided](https://github.com/ballerina-platform/ballerina-standard-library/issues/4890)

## [2.10.1] - 2023-09-27

### Fixed

- [Fix resilient client failure in passthrough scenarios](https://github.com/ballerina-platform/ballerina-standard-library/issues/4824)

## [2.10.0] - 2023-09-15

### Fixed

- [Fix exception when return type of `createInterceptors` function is an array type](https://github.com/ballerina-platform/ballerina-standard-library/issues/4649)
- [Expose HTTP/2 pseudo headers as request headers](https://github.com/ballerina-platform/ballerina-standard-library/issues/4732)
- [Address CVE-2023-33201 bouncy castle Vulnerability](https://github.com/ballerina-platform/ballerina-standard-library/issues/4776)

### Added

- [Add open record support for query parameters](https://github.com/ballerina-platform/ballerina-standard-library/issues/4541)

### Changed

- [Remove interceptor configuration from `http:ListenerConfiguration` and `http:ServiceConfig`](https://github.com/ballerina-platform/ballerina-standard-library/issues/4680)

## [2.9.0] - 2023-06-30

### Added

- [Add query,header and path parameter runtime support for Ballerina builtin types](https://github.com/ballerina-platform/ballerina-standard-library/issues/4526)

### Fixed

- [Fix parsing query parameters fail when curly braces are provided](https://github.com/ballerina-platform/ballerina-standard-library/issues/4565)
- [Address CVE-2023-34462 netty Vulnerability](https://github.com/ballerina-platform/ballerina-standard-library/issues/4599)

### Changed

- [Deprecate listener level interceptors](https://github.com/ballerina-platform/ballerina-standard-library/issues/4420)
- [Improved default error format and message](https://github.com/ballerina-platform/ballerina-standard-library/issues/3961)
- [Move status code errors to `httpscerr` module](https://github.com/ballerina-platform/ballerina-standard-library/issues/4535)

## [2.8.0] - 2023-06-01

### Added

- [Add constraint validation for path, query and header parameters](https://github.com/ballerina-platform/ballerina-standard-library/issues/4371)
- [Expose `http:Request` in the response interceptor path](https://github.com/ballerina-platform/ballerina-standard-library/issues/3964)
- [Allow configuring an interceptor pipeline with a single interceptor](https://github.com/ballerina-platform/ballerina-standard-library/issues/3969)
- [Add runtime support for type referenced type in path parameters](https://github.com/ballerina-platform/ballerina-standard-library/issues/4372)
- [Add finite type support for query, header and path parameters](https://github.com/ballerina-platform/ballerina-standard-library/issues/4374)
- [Support for service level interceptors using `http:InterceptableService`](https://github.com/ballerina-platform/ballerina-standard-library/issues/4401)
- [Allow changing initial window size value for client and the server](https://github.com/ballerina-platform/ballerina-standard-library/issues/490)

### Changed

- [Replace the `regex` module usages with the `lang.regexp` library](https://github.com/ballerina-platform/ballerina-standard-library/issues/4275)

## [2.7.0] - 2023-04-10

### Fixed

- [Fix server push not working with nghttp2 HTTP/2 client](https://github.com/ballerina-platform/ballerina-standard-library/issues/3077)
- [Fix the issue - Errors occur at the SSL Connection creation are hidden](https://github.com/ballerina-platform/ballerina-standard-library/issues/3862)
- [Fix integrate JWT information into `http:RequestContext`](https://github.com/ballerina-platform/ballerina-standard-library/issues/3408)
- [Fix header binding failed with 500 for header record param](https://github.com/ballerina-platform/ballerina-standard-library/issues/4168)
- [TypeReference kind return types gives compile time error in resource functions](https://github.com/ballerina-platform/ballerina-standard-library/issues/4043)
- [HTTP compiler plugin validation for return-types not working properly for record types](https://github.com/ballerina-platform/ballerina-standard-library/issues/3651)
- [HTTP compiler does not report error for returning record with object](https://github.com/ballerina-platform/ballerina-standard-library/issues/4045)
- [HTTP compiler does not report error for invalid path param](https://github.com/ballerina-platform/ballerina-standard-library/issues/4239)
- [Returning 500 when the upstream server is unavailable](https://github.com/ballerina-platform/ballerina-standard-library/issues/2929)
- [Encoded url path with special characters is not working as expected](https://github.com/ballerina-platform/ballerina-standard-library/issues/4033)
- [Make panic behavior consistent with interceptor and non-interceptor services](https://github.com/ballerina-platform/ballerina-standard-library/issues/4250)
- [Fix H2 client connection brake when ALPN resolved to H2](https://github.com/ballerina-platform/ballerina-standard-library/issues/3561)

### Added
- [Make @http:Payload annotation optional for post, put and patch](https://github.com/ballerina-platform/ballerina-standard-library/issues/3276)
- [Introduce new HTTP status code error structure](https://github.com/ballerina-platform/ballerina-standard-library/issues/4101)
- [Support for allowing tuple type in the resource return type](https://github.com/ballerina-platform/ballerina-standard-library/issues/3091)
- [Rewrite compiler plugin to resolve inconsistencies](https://github.com/ballerina-platform/ballerina-standard-library/issues/4152)
- [Add basic path parameter support for client resource methods](https://github.com/ballerina-platform/ballerina-standard-library/issues/4240)

## [2.6.0] - 2023-02-20

### Fixed

- [Fix unnecessary warnings in native-image build](https://github.com/ballerina-platform/ballerina-standard-library/issues/3861)
- [Fix union types getting restricted by compiler plugin](https://github.com/ballerina-platform/ballerina-standard-library/issues/3929)
- [Fix data binding doesn't work for `application/x-www-form-urlencoded`](https://github.com/ballerina-platform/ballerina-standard-library/issues/3979)
- [Multipart boundary is disturbed by the Content-type param value with Double quotes](https://github.com/ballerina-platform/ballerina-standard-library/issues/4083)

### Added

- [Add http/1.1 as the ALPN extension when communicating over HTTP/1.1](https://github.com/ballerina-platform/ballerina-standard-library/issues/3766)
- [Added support for `enum` query params](https://github.com/ballerina-platform/ballerina-standard-library/issues/3924)
- [Introduce `getWithType()` method on request context objects](https://github.com/ballerina-platform/ballerina-standard-library/issues/3090)
- [Introduce `hasKey()` and `keys()` methods on request context objects](https://github.com/ballerina-platform/ballerina-standard-library/issues/4070)

## [2.5.2] - 2022-12-22

### Fixed

- [Application killed due to a panic has the exit code 0](https://github.com/ballerina-platform/ballerina-standard-library/issues/3796)
- [Binary payload retrieved from the `http:Request` has different content-length than the original payload](https://github.com/ballerina-platform/ballerina-standard-library/issues/3662)
- [Address CVE-2022-41915 netty Vulnerability](https://github.com/ballerina-platform/ballerina-standard-library/issues/3833)

## [2.5.1] - 2022-12-01

### Fixed

- [Fix HTTP client creating more than one TCP connection](https://github.com/ballerina-platform/ballerina-standard-library/issues/3720)
- [Fix issues with HTTP/2 listener stop](https://github.com/ballerina-platform/ballerina-standard-library/issues/3553)

## [2.5.0] - 2022-11-29

### Added
- [Kill the application when a resource function panics](https://github.com/ballerina-platform/ballerina-standard-library/issues/2714)
- [Add a grace period for graceful stop of the listener](https://github.com/ballerina-platform/ballerina-standard-library/issues/3277)
- [Add missing HTTP status codes](https://github.com/ballerina-platform/ballerina-standard-library/issues/3393)
- [Make socket configuration configurable in both ListenerConfig and Client config](https://github.com/ballerina-platform/ballerina-standard-library/issues/3246)
- [Populate HATEOAS link's types field based on the resource return type](https://github.com/ballerina-platform/ballerina-standard-library/issues/3404)
- [Add defaultable param support for query parameter](https://github.com/ballerina-platform/ballerina-standard-library/issues/1683)

### Changed
- [Reduce Listener default timeout to 60s and Client default timeout to 30s](https://github.com/ballerina-platform/ballerina-standard-library/issues/3278)
- [API Docs Updated](https://github.com/ballerina-platform/ballerina-standard-library/issues/3463)
- [Improve data binding mime type match](https://github.com/ballerina-platform/ballerina-standard-library/issues/3542)
- [Mark client resource methods as isolated](https://github.com/ballerina-platform/ballerina-standard-library/issues/3705)

### Fixed
- [Fix dispatching logic issue due to double slash in basePath](https://github.com/ballerina-platform/ballerina-standard-library/issues/3543)
- [Fix stacklessConnectionClosed exception while calling backend with well known certs](https://github.com/ballerina-platform/ballerina-standard-library/issues/3507)
- [Compilation failure when creating HTTP service](https://github.com/ballerina-platform/ballerina-standard-library/issues/3590)
- [NPE when a request is sent to a non-existent path while Prometheus Metrics are enabled](https://github.com/ballerina-platform/ballerina-standard-library/issues/3605)
- [H2 client request hangs when ALPN resolved to H1](https://github.com/ballerina-platform/ballerina-standard-library/issues/3650)

## [2.4.0] - 2022-09-08

### Added
- [Implement immediateStop in HTTP listener](https://github.com/ballerina-platform/ballerina-standard-library/issues/1794)
- [Add initial support for HATEOAS](https://github.com/ballerina-platform/ballerina-standard-library/issues/2391)
- [Add IP address to both local and remote addresses](https://github.com/ballerina-platform/ballerina-standard-library/issues/3085)
- [Add proxy support for HTTP2 client](https://github.com/ballerina-platform/module-ballerina-http/pull/1128)
- [Make http2 the default transport in http](https://github.com/ballerina-platform/ballerina-standard-library/issues/454)
- [Add support for client resource methods in HTTP client](https://github.com/ballerina-platform/ballerina-standard-library/issues/3102)
- [Add constraint validation to HTTP payload binding](https://github.com/ballerina-platform/ballerina-standard-library/issues/3108)

### Changed
- [Update default response status as HTTP 201 for POST resources](https://github.com/ballerina-platform/ballerina-standard-library/issues/2469)

### Fixed
- [User-Agent header is set to a default value or empty in http post request](https://github.com/ballerina-platform/ballerina-standard-library/issues/3283)

## [2.3.0] - 2022-05-30

### Added
- [Introduce response and response error interceptors](https://github.com/ballerina-platform/ballerina-standard-library/issues/2684)
- [Allow records to be annotated with @http:Header](https://github.com/ballerina-platform/ballerina-standard-library/issues/2699)
- [Add basic type support for header params in addition to `string`, `string[]`](https://github.com/ballerina-platform/ballerina-standard-library/issues/2807)
- [Allow HTTP caller to respond `error`](https://github.com/ballerina-platform/ballerina-standard-library/issues/2832)
- [Allow HTTP caller to respond `StatusCodeResponse`](https://github.com/ballerina-platform/ballerina-standard-library/issues/2853)
- [Introduce `DefaultErrorInterceptor`](https://github.com/ballerina-platform/ballerina-standard-library/issues/2669)
- [Support `anydata` in service data binding](https://github.com/ballerina-platform/ballerina-standard-library/issues/2530)
- [Support `anydata` in client data binding](https://github.com/ballerina-platform/ballerina-standard-library/issues/2036)
- [Add union type support service data binding](https://github.com/ballerina-platform/ballerina-standard-library/issues/2701)
- [Add union type support client data binding](https://github.com/ballerina-platform/ballerina-standard-library/issues/2883)
- [Add common constants for HTTP status-code responses](https://github.com/ballerina-platform/ballerina-standard-library/issues/1540)
- [Add code-actions to generate interceptor method template](https://github.com/ballerina-platform/ballerina-standard-library/issues/2664)
- [Add OpenAPI definition field in `@http:ServiceConfig`](https://github.com/ballerina-platform/ballerina-standard-library/issues/2881)
- [Introduce new HTTP error types](https://github.com/ballerina-platform/ballerina-standard-library/issues/2845)

### Changed
- [Append the scheme of the HTTP client URL based on the client configurations](https://github.com/ballerina-platform/ballerina-standard-library/issues/2816)
- [Refactor auth-desugar respond with DefaultErrorInterceptor](https://github.com/ballerina-platform/ballerina-standard-library/issues/2823)
- [Hide subtypes of http:Client](https://github.com/ballerina-platform/ballerina-standard-library/issues/504)

### Fixed
- [Validate record field types for resource input params](https://github.com/ballerina-platform/ballerina-standard-library/issues/2862)

## [2.2.1] - 2022-03-02

### Added
- [Add code-actions to generate payload and header parameter templates](https://github.com/ballerina-platform/ballerina-standard-library/issues/2642)
- [Add code-actions to add content-type and cache configuration for response](https://github.com/ballerina-platform/ballerina-standard-library/issues/2662)
- [Allow readonly intersection type for resource signature params and return type](https://github.com/ballerina-platform/ballerina-standard-library/issues/2610)

## [2.2.0] - 2022-02-01

### Added
- [Implement Typed `headers` for HTTP response](https://github.com/ballerina-platform/ballerina-standard-library/issues/2563)
- [Add map<string> data binding support for application/www-x-form-urlencoded](https://github.com/ballerina-platform/ballerina-standard-library/issues/2526)
- [Add compiler validation for payload annotation usage](https://github.com/ballerina-platform/ballerina-standard-library/issues/2561)
- [Add support to provide inline request/response body with `x-form-urlencoded` content](https://github.com/ballerina-platform/ballerina-standard-library/issues/2596)

## [2.1.0] - 2021-12-14

### Added
- [Introduce interceptors at service level](https://github.com/ballerina-platform/ballerina-standard-library/issues/2447)

### Fixed
- [Fix parseHeader() to support multiple header values](https://github.com/ballerina-platform/ballerina-standard-library/issues/2403)
- [Fix HTTP caching failure when using the last-modified header as the validator](https://github.com/ballerina-platform/ballerina-standard-library/issues/2402)
- [Fix HTTP caching failure after the initial Max Age expiry](https://github.com/ballerina-platform/ballerina-standard-library/issues/2435)
- [Mark HTTP Caller as Isolated](https://github.com/ballerina-platform/ballerina-standard-library/issues/2451)

### Changed
- [Rename RequestContext add function to set](https://github.com/ballerina-platform/ballerina-standard-library/issues/2414)
- [Only allow default path in interceptors engaged at listener level](https://github.com/ballerina-platform/ballerina-standard-library/issues/2452)
- [Provide a better way to send with `application/x-www-form-urlencoded`](https://github.com/ballerina-platform/ballerina-standard-library/issues/1705)

## [2.0.1] - 2021-11-20

### Added
- [Introduce request and request error interceptors](https://github.com/ballerina-platform/ballerina-standard-library/issues/2062)

### Fixed
- [Rename Link header name to link](https://github.com/ballerina-platform/ballerina-standard-library/issues/2135)
- [Relax the data-binding restriction for no content status codes](https://github.com/ballerina-platform/ballerina-standard-library/issues/2294)
- [Fix unused variable warning in the package](https://github.com/ballerina-platform/ballerina-standard-library/issues/2384)
- [Fix initiating auth handlers per each request](https://github.com/ballerina-platform/ballerina-standard-library/issues/2394)

### Changed
- [Remove the logs printed from the listeners](https://github.com/ballerina-platform/ballerina-standard-library/issues/2040)
- [Change the runtime execution based on the isolation status](https://github.com/ballerina-platform/ballerina-standard-library/issues/2383)
- [Mark HTTP Service type as distinct](https://github.com/ballerina-platform/ballerina-standard-library/issues/2398)
- [Change the Listener.getConfig() API to return InferredListenerConfiguration](https://github.com/ballerina-platform/ballerina-standard-library/issues/2399)

## [2.0.0] - 2021-10-10

### Added
- [Enable HTTP trace and access log support](https://github.com/ballerina-platform/ballerina-standard-library/issues/1073)
- [Add HATEOS link support](https://github.com/ballerina-platform/ballerina-standard-library/issues/1637)
- [Introduce http:CacheConfig annotation to the resource signature](https://github.com/ballerina-platform/ballerina-standard-library/issues/1533)
- [Add service specific media-type prefix support in http:ServiceConfig annotation](https://github.com/ballerina-platform/ballerina-standard-library/issues/1620)
- [Add support for Map Json as query parameter](https://github.com/ballerina-platform/ballerina-standard-library/issues/1670)
- [Add OAuth2 JWT bearer grant type support](https://github.com/ballerina-platform/ballerina-standard-library/issues/1788)
- [Add authorization with JWTs with multiple scopes](https://github.com/ballerina-platform/ballerina-standard-library/issues/1801)
- [Add support to overwrite the scopes config by resource annotation](https://github.com/ballerina-platform/ballerina-standard-library/issues/973)
- [Introduce introspection resource method to get generated OpenAPI document of the service](https://github.com/ballerina-platform/ballerina-standard-library/issues/1616)
- [Introduce service config treatNilableAsOptional for query and header params](https://github.com/ballerina-platform/ballerina-standard-library/issues/1928)
- [Add support to URL with empty scheme in http:Client](https://github.com/ballerina-platform/ballerina-standard-library/issues/1986)

### Fixed
- [Fix incorrect behaviour of client with mtls](https://github.com/ballerina-platform/ballerina-standard-library/issues/1708)
- [Fix multiple clients created for same route not using respective config](https://github.com/ballerina-platform/ballerina-standard-library/issues/1727)
- [Fix not applying of resource auth annotations for some resources](https://github.com/ballerina-platform/ballerina-standard-library/issues/1838)
- [Fix SSL test failure due to remote address being null](https://github.com/ballerina-platform/ballerina-standard-library/issues/315)
- [Return error when trying to access the payload after responding](https://github.com/ballerina-platform/ballerina-standard-library/issues/514)
- [Fix incorrect compiler error positions for resource](https://github.com/ballerina-platform/ballerina-standard-library/issues/523)
- [Fix performance issue with observability metrics for unique URLs](https://github.com/ballerina-platform/ballerina-standard-library/issues/1630)
- [Fix support for parameter token with escape characters](https://github.com/ballerina-platform/ballerina-standard-library/issues/1925)

## [1.1.0-beta.2] - 2021-07-07

### Fixed
- [Fix the limitation of not supporting different API resources with same end URL Template](https://github.com/ballerina-platform/ballerina-standard-library/issues/1095)
- [Fix dispatching failure when same path param identifiers exist in a different order](https://github.com/ballerina-platform/ballerina-standard-library/issues/342)
- [Respond with 500 response when nil is returned in the presence of the http:Caller as a resource argument](https://github.com/ballerina-platform/ballerina-standard-library/issues/1524)
- [Fix HTTP 'Content-Type' header value overriding while setting the payload for request and response](https://github.com/ballerina-platform/ballerina-standard-library/issues/920)
- [Http compiler-plugin should validate header value type](https://github.com/ballerina-platform/ballerina-standard-library/issues/1480)
- [Allow only the error? as return type when http:Caller is present as resource function arg](https://github.com/ballerina-platform/ballerina-standard-library/issues/1519)
- [Fix missing error of invalid inbound request parameter for forward() method](https://github.com/ballerina-platform/ballerina-standard-library/issues/311)
- [Fix HTTP Circuit Breaker failure when status codes are not provided in the configuration](https://github.com/ballerina-platform/ballerina-standard-library/issues/339)
- [Fix HTTP FailOver client failure when status codes are overridden by an empty array](https://github.com/ballerina-platform/ballerina-standard-library/issues/1598)
- [Fix already built incompatible payload thrown error](https://github.com/ballerina-platform/ballerina-standard-library/issues/1600) 
- [Optional Types Not Supported in HTTP Client Request Operation Target Type](https://github.com/ballerina-platform/ballerina-standard-library/issues/1433)

### Changed
- Rename `http:ListenerLdapUserStoreBasicAuthProvider` as `http:ListenerLdapUserStoreBasicAuthHandler`

## [1.1.0-beta.1] - 2021-05-06

### Added
- [Add contextually expected type inference support for client remote methods](https://github.com/ballerina-platform/ballerina-standard-library/issues/1371)

### Changed
- [Change configuration parameters of listeners and clients to included record parameters](https://github.com/ballerina-platform/ballerina-standard-library/issues/1325)
- Update Netty transport framework version to 4.1.63-Final
- [Mark the HTTP client classes as isolated](https://github.com/ballerina-platform/ballerina-standard-library/issues/1397)

## [1.1.0-alpha8] - 2021-04-22

### Added
- [Implement compiler plugin to validate HTTP service](https://github.com/ballerina-platform/ballerina-standard-library/issues/1102)

## [1.1.0-alpha6] - 2021-04-02

### Added
- [Add enrich header APIs for auth client handlers](https://github.com/ballerina-platform/ballerina-standard-library/issues/584)

### Changed
- Remove usages of `checkpanic` for type narrowing
- Update Stream return type with nil
- Update unused variables with inferred type including error
- Revert "Remove codecov.yml File"
