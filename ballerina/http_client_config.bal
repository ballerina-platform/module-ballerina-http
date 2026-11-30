// Copyright (c) 2022 WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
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

import ballerina/crypto;

# Represents a single service and its related configurations.
#
# + url - URL of the target service
# + secureSocket - Configurations for secure communication with the remote HTTP endpoint
public type TargetService record {|
    string url = "";
    ClientSecureSocket? secureSocket = ();
|};

# Provides a set of configurations for controlling the behaviours when communicating with a remote HTTP endpoint.
# The following fields are inherited from the other configuration records in addition to the `Client`-specific
# configs.
#
# + secureSocket - SSL/TLS security settings for HTTPS connections
# + callTimeout - Total time in seconds that a call may take, from the moment it starts until its response body has
#                 been read, or `0` for no such limit. It covers waiting for a connection from the pool (`poolConfig.waitTime`
#                 still applies within it), making the connection (`socketConfig.connectTimeOut`), writing the request,
#                 and reading the response, including the body bytes that are read after the `http:Response` has been
#                 returned. All the attempts of a call share it, that is its retries (`retryConfig`) and its redirects
#                 (`followRedirects`), and so do the waits between them. When it expires, the HTTP/1.1 connection is
#                 closed and dropped from the pool, or the HTTP/2 stream is reset with `CANCEL`, and the call fails
#                 with an `http:CallTimeoutError`, which is not retried. Unlike `timeout`, it does not restart on activity.
#                 A call can be given a different value with `Client.withDeadline()`
public type ClientConfiguration record {|
    *CommonClientConfiguration;
    ClientSecureSocket? secureSocket = ();
    decimal callTimeout = 0;
|};

# Provides settings related to HTTP/1.x protocol.
public type ClientHttp1Settings record {|
    # Specifies whether to reuse a connection for multiple requests
    KeepAlive keepAlive = KEEPALIVE_AUTO;
    # The chunking behaviour of the request
    Chunking chunking = CHUNKING_AUTO;
    # Proxy server related options
    # # Deprecated
    # This field is deprecated and is honoured only for HTTP/1.1. Use the `proxy` field of the client
    # configuration instead, which applies to all the HTTP versions.
    @deprecated
    ProxyConfig? proxy = ();
|};

# Provides inbound response status line, total header and entity body size threshold configurations.
#
# + maxStatusLineLength - Maximum allowed length for response status line(`HTTP/1.1 200 OK`). Exceeding this limit will
#                         result in a `ClientError`
# + maxHeaderSize - Maximum allowed size for headers. Exceeding this limit will result in a `ClientError`
# + maxEntityBodySize - Maximum allowed size for the entity body. By default it is set to -1 which means there is no
#                       restriction `maxEntityBodySize`, On the Exceeding this limit will result in a `ClientError`
public type ResponseLimitConfigs record {|
    int maxStatusLineLength = 4096;
    int maxHeaderSize = 8192;
    int maxEntityBodySize = -1;
|};

# Provides settings related to HTTP/2 protocol.
#
# + http2PriorKnowledge - Configuration to enable HTTP/2 prior knowledge
# + http2InitialWindowSize - Configuration to change the initial window size of each stream and of the connection.
#                            All streams on a connection share the connection window, so with many concurrent
#                            streams the default of 65535 bytes limits how fast responses arrive. Raise it, for
#                            example to 4194304, when many requests share a connection. The value must be between 0
#                            and 2147483647, the largest window HTTP/2 allows (RFC 9113, section 6.5.2). A value below
#                            65535 shrinks only the stream windows, as the connection window starts at 65535
#                            (RFC 9113, section 6.9.2)
public type ClientHttp2Settings record {|
    boolean http2PriorKnowledge = false;
    int http2InitialWindowSize = 65535;
|};

# Provides configurations for retrying requests on network-level failures and on the configured status codes.
#
# + count - Number of retries after the initial attempt
# + interval - Wait time in seconds before the first retry
# + backOffFactor - Multiplier applied to the wait time before each subsequent retry. `<= 0.0` is treated as `1.0`
# + maxWaitInterval - Maximum wait time in seconds between retries. `0` is treated as 60 seconds
# + statusCodes - HTTP status codes on which the request is retried, in addition to network-level failures
public type RetryConfig record {|
    int count = 0;
    decimal interval = 0;
    float backOffFactor = 0.0;
    decimal maxWaitInterval = 0;
    int[] statusCodes = [];
|};

# Provides configurations for facilitating secure communication with a remote HTTP endpoint.
#
# + enable - Enable SSL validation
# + cert - Configurations associated with `crypto:TrustStore` or single certificate file that the client trusts
# + key - Configurations associated with `crypto:KeyStore` or combination of certificate and private key of the client
# + protocol - SSL/TLS protocol related options
# + certValidation - Certificate validation against OCSP_CRL, OCSP_STAPLING related options
# + ciphers - List of ciphers to be used
#             eg: TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256, TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA
# + verifyHostName - Enable/disable host name verification
# + shareSession - Setting `shareSession` to `false` does not prevent TLS handshakes. It asks for sessions not to be
#                  reused, on a best-effort basis (the session is invalidated and the
#                  session cache is disabled): TLS 1.3 session tickets may still permit a server to resume a session
# + handshakeTimeout - SSL handshake time out
# + sessionTimeout - SSL session time out
# + serverName - Server name indication(SNI) to be used. If this is not present, hostname from the target URL will be used
public type ClientSecureSocket record {|
    boolean enable = true;
    crypto:TrustStore|string cert?;
    crypto:KeyStore|CertKey key?;
    record {|
        Protocol name;
        string[] versions = [];
    |} protocol?;
    record {|
        CertValidationType 'type = OCSP_STAPLING;
        int cacheSize;
        int cacheValidityPeriod;
    |} certValidation?;
    string[] ciphers?;
    boolean verifyHostName = true;
    boolean shareSession = true;
    decimal handshakeTimeout?;
    decimal sessionTimeout?;
    string serverName?;
|};

# Provides configurations for controlling the endpoint's behaviour in response to HTTP redirect related responses.
# The response status codes of 301, 302, and 303 are redirected using a GET request while 300, 305, 307, and 308
# status codes use the original request HTTP method during redirection.
#
# + enabled - Enable/disable redirection
# + maxCount - Maximum number of redirects to follow
# + allowAuthHeaders - By default Authorization and Proxy-Authorization headers are removed from the redirect requests.
#                      Set it to true if Auth headers are needed to be sent during the redirection
public type FollowRedirects record {|
    boolean enabled = false;
    int maxCount = 5;
    boolean allowAuthHeaders = false;
|};

# Defines the protocol used to communicate with the proxy server.
public enum ProxyProtocol {
    # HTTP proxy protocol
    HTTP,
    # SOCKS4 proxy protocol
    SOCKS4,
    # SOCKS5 proxy protocol
    SOCKS5
}

# Proxy server configurations to be used with the HTTP client endpoint.
#
# + host - Host name of the proxy server
# + port - Proxy server port
# + userName - Proxy server username
# + password - proxy server password. This is ignored for `SOCKS4` proxies, which do not support password authentication
# + protocol - Protocol used to communicate with the proxy server. If not specified, `HTTP` is used
public type ProxyConfig record {|
    string host = "";
    int port = 0;
    string userName = "";
    string password = "";
    ProxyProtocol protocol?;
|};

# Client configuration for cookies.
#
# + enabled - User agents provide users with a mechanism for disabling or enabling cookies
# + maxCookiesPerDomain - Maximum number of cookies per domain, which is 50
# + maxTotalCookieCount - Maximum number of total cookies allowed to be stored in cookie store, which is 3000
# + blockThirdPartyCookies - User can block cookies from third party responses and refuse to send cookies for third party requests, if needed
# + persistentCookieHandler - To manage persistent cookies, users are provided with a mechanism for specifying a persistent cookie store with their own mechanism
#                             which references the persistent cookie handler or specifying the CSV persistent cookie handler. If not specified any, only the session cookies are used
public type CookieConfig record {|
     boolean enabled = false;
     int maxCookiesPerDomain = 50;
     int maxTotalCookieCount = 3000;
     boolean blockThirdPartyCookies = true;
     PersistentCookieHandler persistentCookieHandler?;
|};

# Provides settings related to client socket configuration.
#
# + connectTimeOut - Connect timeout of the channel in seconds. It covers only making the TCP connection (and not the
# TLS handshake or any waiting for the response). If the Channel does not support connect operation,
# this property is not used at all, and therefore will be ignored.
# + receiveBufferSize - Sets the SO_RCVBUF option to the specified value for this Socket.
# + sendBufferSize - Sets the SO_SNDBUF option to the specified value for this Socket.
# + tcpNoDelay - Enable/disable TCP_NODELAY (disable/enable Nagle's algorithm).
# + socketReuse - Enable/disable the SO_REUSEADDR socket option.
# + keepAlive - Enable/disable SO_KEEPALIVE.
public type ClientSocketConfig record {|
    decimal connectTimeOut = 15;
    int receiveBufferSize = 1048576;
    int sendBufferSize = 1048576;
    boolean tcpNoDelay = true;
    boolean socketReuse = true;
    boolean keepAlive = false;
|};

# Represents HTTP methods.
public enum Method {
    GET,
    POST,
    PUT,
    DELETE,
    PATCH,
    HEAD,
    OPTIONS
}
