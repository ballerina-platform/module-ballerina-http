# Static Code Rules: Ballerina HTTP Library

This document describes the static code rules that the HTTP library provides to the Ballerina static code analysis tool. The conditions that trigger each rule are specified in the [specification](spec/spec.md#18-static-code-rules).

| Id               | Kind          | Description                                                                                                                                     |
|------------------|---------------|-------------------------------------------------------------------------------------------------------------------------------------------------|
| ballerina/http:1 | VULNERABILITY | [Avoid allowing default resource accessor](#1-avoid-allowing-default-resource-accessor)                                                       |
| ballerina/http:2 | VULNERABILITY | [Avoid permissive Cross-Origin Resource Sharing](#2-avoid-permissive-cross-origin-resource-sharing)                                           |
| ballerina/http:3 | VULNERABILITY | [Server-side requests should not be vulnerable to traversing attacks](#3-server-side-requests-should-not-be-vulnerable-to-traversing-attacks) |
| ballerina/http:4 | VULNERABILITY | [HTTP request redirections should not be open to forging attacks](#4-http-request-redirections-should-not-be-open-to-forging-attacks)         |
| ballerina/http:5 | VULNERABILITY | [Avoid allowing credentials with a wildcard Cross-Origin Resource Sharing origin](#5-avoid-allowing-credentials-with-a-wildcard-cross-origin-resource-sharing-origin) |
| ballerina/http:6 | VULNERABILITY | [Avoid disabling TLS certificate or host name validation](#6-avoid-disabling-tls-certificate-or-host-name-validation) |
| ballerina/http:7 | VULNERABILITY | [Avoid using weak TLS protocol versions](#7-avoid-using-weak-tls-protocol-versions) |
| ballerina/http:8 | VULNERABILITY | [Avoid forwarding authorization headers across redirects](#8-avoid-forwarding-authorization-headers-across-redirects) |
| ballerina/http:9 | VULNERABILITY | [Avoid creating cookies without the secure and httpOnly flags](#9-avoid-creating-cookies-without-the-secure-and-httponly-flags) |
| ballerina/http:10 | VULNERABILITY | [Avoid disabling TLS validation on the authentication provider client](#10-avoid-disabling-tls-validation-on-the-authentication-provider-client) |
| ballerina/http:11 | VULNERABILITY | [Avoid accepting JSON Web Tokens without verification](#11-avoid-accepting-json-web-tokens-without-verification) |
| ballerina/http:12 | VULNERABILITY | [Avoid authenticating requests without authorizing them](#12-avoid-authenticating-requests-without-authorizing-them) |
| ballerina/http:13 | VULNERABILITY | [Avoid accepting credentials over a listener without TLS](#13-avoid-accepting-credentials-over-a-listener-without-tls) |
| ballerina/http:14 | VULNERABILITY | [Caller redirections should not be open to forging attacks](#14-caller-redirections-should-not-be-open-to-forging-attacks) |
| ballerina/http:15 | VULNERABILITY | [Avoid accepting request bodies of unlimited size](#15-avoid-accepting-request-bodies-of-unlimited-size) |
| ballerina/http:16 | VULNERABILITY | [Avoid allowing shared caches to store responses that require authentication](#16-avoid-allowing-shared-caches-to-store-responses-that-require-authentication) |
| ballerina/http:17 | VULNERABILITY | [Avoid disclosing the server product version in the server response header](#17-avoid-disclosing-the-server-product-version-in-the-server-response-header) |
| ballerina/http:18 | VULNERABILITY | [Avoid serving authenticated responses from a cache without revalidation](#18-avoid-serving-authenticated-responses-from-a-cache-without-revalidation) |
| ballerina/http:19 | VULNERABILITY | [Avoid sharing a client response cache across callers when credentials are configured](#19-avoid-sharing-a-client-response-cache-across-callers-when-credentials-are-configured) |

## 1. Avoid allowing default resource accessor

Using a default resource accessor allows resources to handle any HTTP method, creating CSRF vulnerabilities.

| Property              | Description |
|-----------------------|-------------|
| **Rule ID**           | ballerina/http:1 |
| **Rule Kind**         | Vulnerability |
| **CWE**               | [CWE-352](https://cwe.mitre.org/data/definitions/352.html) |
| **OWASP Top 10:2025** | [A01 Broken Access Control](https://owasp.org/Top10/2025/A01_2025-Broken_Access_Control/) |

### 1.1. Why this is an issue?

Using a default resource accessor allows the resource to handle any HTTP method, including both safe and unsafe operations. HTTP methods are categorized as either **safe** or **unsafe** based on their intended purpose:

- **Safe HTTP methods** (GET, HEAD, OPTIONS) are designed for read-only operations that should not modify server state
- **Unsafe HTTP methods** (POST, PUT, DELETE) are intended for operations that change application state

### 1.2. What is the potential impact?

This creates significant security vulnerabilities, particularly with Cross-Site Request Forgery (CSRF) attacks, since CSRF protections typically only guard unsafe HTTP methods. Attackers can exploit this by performing state-changing operations through methods that should be read-only.

### 1.3. How can I fix this?

Explicitly define the authorized HTTP methods for each resource and ensure safe HTTP methods are only used for read-only operations.

**Non-compliant code:**

```ballerina
service / on new http:Listener(9090) {
    // Default resource accessor is used
    resource function default users(string id) returns string {
        ...
    }
}
```

**Compliant code:**

```ballerina
service / on new http:Listener(9090) {
    // Use explicit HTTP method
    resource function get users(string id) returns string {
        ...
    }
}
```

### 1.4. Additional Resources

- OWASP - [Top 10 2021 Category A1 - Broken Access Control](https://owasp.org/Top10/A01_2021-Broken_Access_Control/)
- OWASP - [Top 10 2021 Category A4 - Insecure Design](https://owasp.org/Top10/A04_2021-Insecure_Design/)
- OWASP - [Top 10 2017 Category A5 - Broken Access Control](https://owasp.org/www-project-top-ten/2017/A5_2017-Broken_Access_Control/)
- CWE - [CWE-352 - Cross-Site Request Forgery (CSRF)](https://cwe.mitre.org/data/definitions/352)
- [OWASP: Cross-Site Request Forgery](https://owasp.org/www-community/attacks/csrf)

## 2. Avoid permissive Cross-Origin Resource Sharing

Permissive CORS configuration allowing any origin can expose resources to unauthorized access.

| Property              | Description |
|-----------------------|-------------|
| **Rule ID**           | ballerina/http:2 |
| **Rule Kind**         | Vulnerability |
| **CWE**               | [CWE-942](https://cwe.mitre.org/data/definitions/942.html) |
| **OWASP Top 10:2025** | [A02 Security Misconfiguration](https://owasp.org/Top10/2025/A02_2025-Security_Misconfiguration/) |

### 2.1. Why this is an issue?

Cross-Origin Resource Sharing (CORS) is a mechanism that allows restricted resources on a web page to be requested from another domain outside the domain from which the resource originated. A permissive CORS configuration that allows any origin (`*`) to access server resources can lead to security vulnerabilities.

### 2.2. What is the potential impact?

This can lead to security vulnerabilities, including:

- Cross-Site Request Forgery (CSRF) attacks, when `allowCredentials` is enabled and the service accepts state-changing requests authenticated by browser-sent credentials such as cookies. CORS is not a CSRF protection mechanism by itself.
- Unauthorized data access from malicious websites
- Exposure of sensitive information to untrusted domains

### 2.3. How can I fix this?

Avoid using wildcard (`*`) in the `allowOrigins` configuration of CORS. Instead, explicitly define specific origins that are authorized to access the resources.

**Non-compliant code:**

```ballerina
@http:ServiceConfig {
    cors: {
        // Wildcard origin is used
        allowOrigins: ["*"]
    }
}
service /api/v1 on new http:Listener(9090) {
    ...
}
```

**Compliant code:**

```ballerina
@http:ServiceConfig {
    cors: {
        // Specific origins are defined
        allowOrigins: ["https://example.com", "https://another-example.com"]
    }
}
service /api/v1 on new http:Listener(9090) {
    ...
}
```

### 2.4. Additional Resources

- OWASP - [Top 10 2021 Category A5 - Security Misconfiguration](https://owasp.org/Top10/A05_2021-Security_Misconfiguration/)
- OWASP - [Top 10 2021 Category A7 - Identification and Authentication Failures](https://owasp.org/Top10/A07_2021-Identification_and_Authentication_Failures/)
- [developer.mozilla.org](https://developer.mozilla.org/en-US/docs/Web/HTTP/CORS) - CORS
- [developer.mozilla.org](https://developer.mozilla.org/en-US/docs/Web/Security/Same-origin_policy) - Same origin policy
- OWASP - [Top 10 2017 Category A6 - Security Misconfiguration](https://owasp.org/www-project-top-ten/2017/A6_2017-Security_Misconfiguration)
- [OWASP HTML5 Security Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/HTML5_Security_Cheat_Sheet.html#cross-origin-resource-sharing) - Cross Origin Resource Sharing
- CWE - [CWE-346 - Origin Validation Error](https://cwe.mitre.org/data/definitions/346)
- CWE - [CWE-942 - Overly Permissive Cross-domain Whitelist](https://cwe.mitre.org/data/definitions/942)

## 3. Server-side requests should not be vulnerable to traversing attacks

User input in server-side requests can enable SSRF attacks against internal systems.

| Property              | Description |
|-----------------------|-------------|
| **Rule ID**           | ballerina/http:3 |
| **Rule Kind**         | Vulnerability |
| **CWE**               | [CWE-918](https://cwe.mitre.org/data/definitions/918.html) |
| **OWASP Top 10:2025** | [A01 Broken Access Control](https://owasp.org/Top10/2025/A01_2025-Broken_Access_Control/) |

### 3.1. Why this is an issue?

Server-Side Request Forgery (SSRF) is a vulnerability that allows attackers to induce the server-side application to make requests to an unintended location. When applications accept user input that influences server-side HTTP requests without proper validation or sanitization, attackers can manipulate these requests.

### 3.2. What is the potential impact?

SSRF attacks can enable attackers to:

- Access internal services behind firewalls
- Scan internal networks for vulnerabilities
- Interact with metadata services in cloud environments
- Perform denial-of-service attacks
- Leverage server privileges to access restricted resources

SSRF attacks are particularly dangerous in cloud environments where metadata services can expose sensitive information such as credentials and configuration data.

Common attack patterns include:

- Manipulating URL parameters to reach internal IPs (e.g., `127.0.0.1`, `192.168.x.x`)
- Using alternate encoding schemes to bypass filters (e.g., decimal IPs, hex encoding)
- Abusing URL redirects to reach internal resources
- Using DNS rebinding to bypass hostname-based restrictions
- Exploiting non-HTTP URL schemes like `file://`, `gopher://`, or `dict://`

### 3.3. How can I fix this?

Avoid using user input directly in server-side HTTP requests. Instead, validate and sanitize all user inputs to ensure they conform to expected formats and values before using them in any server-side operations.

This rule detects only client resource access actions, such as `userClient->/users/[id]`, where a computed path segment is a parameter of the enclosing resource, or a field or member access on one, such as `[user.id]` or `[ids[0]]`. It does not analyze remote method invocations such as `userClient->get(path)`, URLs passed to the client constructor, or values derived from parameters through other expressions such as local variables, string templates or function calls. The absence of this issue therefore does not mean that the service is free of SSRF vulnerabilities.

**Non-compliant code:**

```ballerina
service /api/v1 on new http:Listener(8080) {
    resource function get users(string id) returns http:Response|error {
        http:Client userClient = check new ("http://example.com");
        // User input is used directly in the URL
        return userClient->/users/[id];
    }
}
```

**Compliant code:**

```ballerina
service /api/v1 on new http:Listener(8080) {
    resource function get users(string id) returns http:Response|error {
        // Validate the user input
        string validatedId = check getValidatedId(id);
        http:Client userClient = check new ("http://example.com");
        return userClient->/users/[validatedId];
    }
}
```

### 3.4. Additional Resources

- OWASP - [Top 10 2021 Category A10 - Server-Side Request Forgery (SSRF)](https://owasp.org/Top10/A10_2021-Server-Side_Request_Forgery_%28SSRF%29/)
- OWASP - [Top 10 2017 Category A5 - Broken Access Control](https://owasp.org/www-project-top-ten/2017/A5_2017-Broken_Access_Control)
- CWE - [CWE-20 - Improper Input Validation](https://cwe.mitre.org/data/definitions/20)
- CWE - [CWE-918 - Server-Side Request Forgery (SSRF)](https://cwe.mitre.org/data/definitions/918)
- STIG Viewer - [Application Security and Development: V-222609](https://stigviewer.com/stigs/application_security_and_development/2024-12-06/finding/V-222609) - The application must not be subject to input handling vulnerabilities.

## 4. HTTP request redirections should not be open to forging attacks

Unvalidated user input in redirect URLs can enable phishing and malware distribution attacks.

| Property              | Description |
|-----------------------|-------------|
| **Rule ID**           | ballerina/http:4 |
| **Rule Kind**         | Vulnerability |
| **CWE**               | [CWE-601](https://cwe.mitre.org/data/definitions/601.html) |
| **OWASP Top 10:2025** | [A01 Broken Access Control](https://owasp.org/Top10/2025/A01_2025-Broken_Access_Control/) |

### 4.1. Why this is an issue?

Open redirects occur when an application accepts user-controlled input that specifies a URL to which the user will be redirected. When these redirects are implemented without proper validation, attackers can craft redirection URLs to malicious sites.

### 4.2. What is the potential impact?

These vulnerabilities can lead to several security threats:

- **Phishing attacks:** Users are redirected to malicious sites that impersonate legitimate services
- **Credential theft:** Redirects to sites designed to steal authentication information
- **Malware distribution:** Redirects to malicious downloads
- **Security control bypass:** Leveraging user trust in the original domain
- **Cross-site scripting (XSS):** Through `javascript:` URI schemes in some browsers

Common vulnerable patterns include:

- Directly using user-supplied URLs in Location headers
- Insufficient validation of redirect destinations
- Allowing protocol-relative URLs that can lead to unexpected destinations
- Validating only prefixes of redirect URLs, which can be bypassed
- Relying on blocklists instead of allowlists for URL validation

### 4.3. How can I fix this?

Avoid using user input directly in redirection URLs. Instead, validate and sanitize all user inputs to ensure they conform to expected formats and values before using them in redirect operations.

**Non-compliant code:**

```ballerina
service /api/v1 on new http:Listener(8080) {
    resource function get redirect(string location) returns http:TemporaryRedirect {
        return {
            headers: {
                // User input is used directly in the Location header
                "Location": location
            }
        };
    }
}
```

**Compliant code:**

```ballerina
service /api/v1 on new http:Listener(8080) {
    resource function get redirect(string location) returns http:TemporaryRedirect|error {
        // Validate the user input
        string validatedLocation = check getValidatedLocation(location);
        return {
            headers: {
                "Location": validatedLocation
            }
        };
    }
}
```

### 4.4. Additional Resources

- OWASP - [Top 10 2021 Category A1 - Broken Access Control](https://owasp.org/Top10/A01_2021-Broken_Access_Control/)
- OWASP - [Top 10 2017 Category A5 - Broken Access Control](https://owasp.org/www-project-top-ten/2017/A5_2017-Broken_Access_Control)
- CWE - [CWE-20 - Improper Input Validation](https://cwe.mitre.org/data/definitions/20)
- CWE - [CWE-601 - URL Redirection to Untrusted Site ('Open Redirect')](https://cwe.mitre.org/data/definitions/601)

## 5. Avoid allowing credentials with a wildcard Cross-Origin Resource Sharing origin

A wildcard origin combined with credentials lets any site make authenticated cross-origin requests.

| Property              | Description |
|-----------------------|-------------|
| **Rule ID**           | ballerina/http:5 |
| **Rule Kind**         | Vulnerability |
| **CWE**               | [CWE-942](https://cwe.mitre.org/data/definitions/942.html), [CWE-346](https://cwe.mitre.org/data/definitions/346.html) |
| **OWASP Top 10:2025** | [A01 Broken Access Control](https://owasp.org/Top10/2025/A01_2025-Broken_Access_Control/) |

### 5.1. Why this is an issue?

A wildcard origin on its own exposes only unauthenticated responses. Combined with `allowCredentials: true` it allows any site to issue cross-origin requests that carry the user's cookies or authorization header, and to read the responses. Browsers reject this combination, which means the service is either relying on a non-browser client or the configuration does not do what its author intended.

### 5.2. What is the potential impact?

Every endpoint the service exposes becomes callable, with the user's credentials attached, from any page the user visits.

### 5.3. How can I fix this?

Name the origins that are allowed to send credentials.

**Non-compliant code:**

```ballerina
@http:ServiceConfig {
    cors: {
        allowOrigins: ["*"],
        allowCredentials: true
    }
}
service /api on new http:Listener(9090) {
}
```

**Compliant code:**

```ballerina
@http:ServiceConfig {
    cors: {
        allowOrigins: ["https://app.example.com"],
        allowCredentials: true
    }
}
service /api on new http:Listener(9090) {
}
```

### 5.4. Additional Resources

- [CWE-942: Permissive Cross-domain Policy with Untrusted Domains](https://cwe.mitre.org/data/definitions/942.html)
- [CWE-346: Origin Validation Error](https://cwe.mitre.org/data/definitions/346.html)
- [OWASP Top 10:2025 A01 Broken Access Control](https://owasp.org/Top10/2025/A01_2025-Broken_Access_Control/)

## 6. Avoid disabling TLS certificate or host name validation

Switching off either check leaves the connection open to interception while it still looks encrypted.

| Property              | Description |
|-----------------------|-------------|
| **Rule ID**           | ballerina/http:6 |
| **Rule Kind**         | Vulnerability |
| **CWE**               | [CWE-295](https://cwe.mitre.org/data/definitions/295.html), [CWE-297](https://cwe.mitre.org/data/definitions/297.html) |
| **OWASP Top 10:2025** | [A07 Authentication Failures](https://owasp.org/Top10/2025/A07_2025-Authentication_Failures/) |

### 6.1. Why this is an issue?

`enable: false` turns off SSL for the client entirely. `verifyHostName: false` keeps the encrypted channel but stops checking that the certificate was issued for the host being contacted, so any party holding a certificate the client trusts, for any host, can terminate the connection. Both fields default to `true`, so only an explicit assignment weakens the connection.

### 6.2. What is the potential impact?

An attacker on the network path can present their own certificate and read or modify everything the client sends and receives, including credentials, while the transport still appears secure.

### 6.3. How can I fix this?

Leave both at their defaults and supply the certificate the server presents.

**Non-compliant code:**

```ballerina
http:Client apiClient = check new ("https://api.example.com", secureSocket = {
    enable: false,
    verifyHostName: false
});
```

**Compliant code:**

```ballerina
http:Client apiClient = check new ("https://api.example.com", secureSocket = {
    cert: "/path/to/public.crt"
});
```

### 6.4. Additional Resources

- [CWE-295: Improper Certificate Validation](https://cwe.mitre.org/data/definitions/295.html)
- [CWE-297: Improper Validation of Certificate with Host Mismatch](https://cwe.mitre.org/data/definitions/297.html)
- [OWASP Top 10:2025 A07 Authentication Failures](https://owasp.org/Top10/2025/A07_2025-Authentication_Failures/)

## 7. Avoid using weak TLS protocol versions

TLS 1.0, TLS 1.1 and the SSL family are withdrawn and should not be named.

| Property              | Description |
|-----------------------|-------------|
| **Rule ID**           | ballerina/http:7 |
| **Rule Kind**         | Vulnerability |
| **CWE**               | [CWE-326](https://cwe.mitre.org/data/definitions/326.html), [CWE-327](https://cwe.mitre.org/data/definitions/327.html) |
| **OWASP Top 10:2025** | [A04 Cryptographic Failures](https://owasp.org/Top10/2025/A04_2025-Cryptographic_Failures/) |

### 7.1. Why this is an issue?

The SSL protocol family is broken outright. TLS 1.0 and TLS 1.1 rely on MD5 and SHA-1 in the handshake and lack the modern cipher suites, which leaves them open to downgrade and padding-oracle attacks. Naming any of them, on a client or a listener, pins the endpoint to a version a current peer should refuse.

### 7.2. What is the potential impact?

An attacker able to influence the negotiation can hold the connection at a weak version and attack the encryption itself rather than having to defeat a current one.

### 7.3. How can I fix this?

Name only TLS 1.2 and TLS 1.3, or leave `protocol` unset and take the runtime's defaults.

**Non-compliant code:**

```ballerina
http:Client apiClient = check new ("https://api.example.com", secureSocket = {
    cert: "/path/to/public.crt",
    protocol: {
        name: http:SSL,
        versions: ["TLSv1.0", "TLSv1.1"]
    }
});
```

**Compliant code:**

```ballerina
http:Client apiClient = check new ("https://api.example.com", secureSocket = {
    cert: "/path/to/public.crt",
    protocol: {
        name: http:TLS,
        versions: ["TLSv1.2", "TLSv1.3"]
    }
});
```

### 7.4. Additional Resources

- [CWE-326: Inadequate Encryption Strength](https://cwe.mitre.org/data/definitions/326.html)
- [CWE-327: Use of a Broken or Risky Cryptographic Algorithm](https://cwe.mitre.org/data/definitions/327.html)
- [OWASP Top 10:2025 A04 Cryptographic Failures](https://owasp.org/Top10/2025/A04_2025-Cryptographic_Failures/)

## 8. Avoid forwarding authorization headers across redirects

The redirect target is chosen by the server being called, not by the caller.

| Property              | Description |
|-----------------------|-------------|
| **Rule ID**           | ballerina/http:8 |
| **Rule Kind**         | Vulnerability |
| **CWE**               | [CWE-200](https://cwe.mitre.org/data/definitions/200.html), [CWE-522](https://cwe.mitre.org/data/definitions/522.html) |
| **OWASP Top 10:2025** | [A04 Cryptographic Failures](https://owasp.org/Top10/2025/A04_2025-Cryptographic_Failures/) |

### 8.1. Why this is an issue?

The client strips `Authorization` and `Proxy-Authorization` from a redirected request by default. Setting `allowAuthHeaders: true` sends them on to whatever host the redirect names, and that host is chosen by the response rather than by the code.

### 8.2. What is the potential impact?

A compromised or merely misconfigured upstream can collect the caller's credentials by answering with a redirect to a host it controls.

### 8.3. How can I fix this?

Leave `allowAuthHeaders` at its default of `false` and authenticate to the redirect target explicitly if that is genuinely required.

**Non-compliant code:**

```ballerina
http:Client apiClient = check new ("https://api.example.com", followRedirects = {
    enabled: true,
    allowAuthHeaders: true
});
```

**Compliant code:**

```ballerina
http:Client apiClient = check new ("https://api.example.com", followRedirects = {
    enabled: true
});
```

### 8.4. Additional Resources

- [CWE-200: Exposure of Sensitive Information to an Unauthorized Actor](https://cwe.mitre.org/data/definitions/200.html)
- [CWE-522: Insufficiently Protected Credentials](https://cwe.mitre.org/data/definitions/522.html)
- [OWASP Top 10:2025 A04 Cryptographic Failures](https://owasp.org/Top10/2025/A04_2025-Cryptographic_Failures/)

## 9. Avoid creating cookies without the secure and httpOnly flags

Both flags default to `false`, so omitting them is as much a defect as disabling them.

| Property              | Description |
|-----------------------|-------------|
| **Rule ID**           | ballerina/http:9 |
| **Rule Kind**         | Vulnerability |
| **CWE**               | [CWE-614](https://cwe.mitre.org/data/definitions/614.html), [CWE-1004](https://cwe.mitre.org/data/definitions/1004.html) |
| **OWASP Top 10:2025** | [A07 Authentication Failures](https://owasp.org/Top10/2025/A07_2025-Authentication_Failures/) |

### 9.1. Why this is an issue?

Without `secure` the cookie is sent over plaintext HTTP, where anyone on the path can read it. Without `httpOnly` it is readable from JavaScript, which turns any cross-site scripting flaw on the origin into session theft. `http:CookieOptions` defaults both to `false`, so a cookie carrying a session or any other credential is insecure unless the author sets them.

The rule reports a flag that is explicitly `false` and, separately, a construction that leaves either flag unset.

### 9.2. What is the potential impact?

A session cookie can be captured from the network or read by injected script, and either gives the attacker the user's session.

### 9.3. How can I fix this?

Set both flags when creating a cookie.

**Non-compliant code:**

```ballerina
http:Cookie sessionCookie = new ("session", sessionId);
```

**Compliant code:**

```ballerina
http:Cookie sessionCookie = new ("session", sessionId, secure = true, httpOnly = true);
```

### 9.4. Additional Resources

- [CWE-614: Sensitive Cookie in HTTPS Session Without 'Secure' Attribute](https://cwe.mitre.org/data/definitions/614.html)
- [CWE-1004: Sensitive Cookie Without 'HttpOnly' Flag](https://cwe.mitre.org/data/definitions/1004.html)
- [OWASP Top 10:2025 A07 Authentication Failures](https://owasp.org/Top10/2025/A07_2025-Authentication_Failures/)

## 10. Avoid disabling TLS validation on the authentication provider client

The token endpoint client has its own secure socket, separate from the client's own.

| Property              | Description |
|-----------------------|-------------|
| **Rule ID**           | ballerina/http:10 |
| **Rule Kind**         | Vulnerability |
| **CWE**               | [CWE-295](https://cwe.mitre.org/data/definitions/295.html) |
| **OWASP Top 10:2025** | [A07 Authentication Failures](https://owasp.org/Top10/2025/A07_2025-Authentication_Failures/) |

### 10.1. Why this is an issue?

A client's `auth` configuration carries its own client for reaching the token or JWKS endpoint. Securing the client's own `secureSocket` while setting `disable: true` on the one inside `auth` is easy to do by accident, and it leaves the credential exchange itself unprotected.

### 10.2. What is the potential impact?

The identity provider's response is accepted from any host able to answer, which undermines every authentication decision made from it, including the tokens the client then presents elsewhere.

### 10.3. How can I fix this?

Validate the certificate on the authentication provider's client too.

**Non-compliant code:**

```ballerina
http:Client apiClient = check new ("https://api.example.com", auth = {
    tokenUrl: "https://idp.example.com/token",
    clientId: "client-id",
    clientSecret: clientSecret,
    secureSocket: {disable: true}
});
```

**Compliant code:**

```ballerina
http:Client apiClient = check new ("https://api.example.com", auth = {
    tokenUrl: "https://idp.example.com/token",
    clientId: "client-id",
    clientSecret: clientSecret,
    secureSocket: {cert: "/path/to/public.crt"}
});
```

### 10.4. Additional Resources

- [CWE-295: Improper Certificate Validation](https://cwe.mitre.org/data/definitions/295.html)
- [OWASP Top 10:2025 A07 Authentication Failures](https://owasp.org/Top10/2025/A07_2025-Authentication_Failures/)

## 11. Avoid accepting JSON Web Tokens without verification

Each omitted field removes a check rather than defaulting to a safe value.

| Property              | Description |
|-----------------------|-------------|
| **Rule ID**           | ballerina/http:11 |
| **Rule Kind**         | Vulnerability |
| **CWE**               | [CWE-347](https://cwe.mitre.org/data/definitions/347.html) |
| **OWASP Top 10:2025** | [A07 Authentication Failures](https://owasp.org/Top10/2025/A07_2025-Authentication_Failures/) |

### 11.1. Why this is an issue?

`signatureConfig`, `issuer` and `audience` are all optional on a JWT validator configuration. With no `signatureConfig` the signature is never verified, so any self-signed token is accepted. With no `issuer` or `audience` a token genuinely issued by the same provider, but for a different service or tenant, is accepted here as well.

A record carrying only `scopes` is indistinguishable from a file user store configuration, so the rule identifies a JWT validator by a field that appears on no other listener authentication configuration and leaves the ambiguous case alone.

### 11.2. What is the potential impact?

Without a signature check, anyone can mint a token granting themselves whatever claims they choose. Without issuer and audience checks, one service's token becomes a key to every service that trusts the same provider.

### 11.3. How can I fix this?

Configure the signature check and pin both the issuer and the audience.

**Non-compliant code:**

```ballerina
@http:ServiceConfig {
    auth: [
        {
            issuer: "wso2",
            audience: "ballerina",
            scopes: ["admin"]
        }
    ]
}
service /api on securedListener {
}
```

**Compliant code:**

```ballerina
@http:ServiceConfig {
    auth: [
        {
            issuer: "wso2",
            audience: "ballerina",
            signatureConfig: {certFile: "/path/to/public.crt"},
            scopes: ["admin"]
        }
    ]
}
service /api on securedListener {
}
```

### 11.4. Additional Resources

- [CWE-347: Improper Verification of Cryptographic Signature](https://cwe.mitre.org/data/definitions/347.html)
- [OWASP Top 10:2025 A07 Authentication Failures](https://owasp.org/Top10/2025/A07_2025-Authentication_Failures/)

## 12. Avoid authenticating requests without authorizing them

Authentication establishes who the caller is; it does not decide what they may do.

| Property              | Description |
|-----------------------|-------------|
| **Rule ID**           | ballerina/http:12 |
| **Rule Kind**         | Vulnerability |
| **CWE**               | [CWE-862](https://cwe.mitre.org/data/definitions/862.html) |
| **OWASP Top 10:2025** | [A01 Broken Access Control](https://owasp.org/Top10/2025/A01_2025-Broken_Access_Control/) |

### 12.1. Why this is an issue?

A listener authentication configuration without `scopes` authenticates the caller and then allows every caller it managed to authenticate. Any valid credential issued by the provider grants full access to the service, which makes authentication stand in for authorization.

### 12.2. What is the potential impact?

Every account the identity provider knows about can reach every resource the service exposes, regardless of what that account is meant to be able to do.

### 12.3. How can I fix this?

Declare the scopes the service requires, at the service or the resource.

**Non-compliant code:**

```ballerina
@http:ServiceConfig {
    auth: [
        {
            issuer: "wso2",
            audience: "ballerina",
            signatureConfig: {certFile: "/path/to/public.crt"}
        }
    ]
}
service /api on securedListener {
}
```

**Compliant code:**

```ballerina
@http:ServiceConfig {
    auth: [
        {
            issuer: "wso2",
            audience: "ballerina",
            signatureConfig: {certFile: "/path/to/public.crt"},
            scopes: ["admin"]
        }
    ]
}
service /api on securedListener {
}
```

### 12.4. Additional Resources

- [CWE-862: Missing Authorization](https://cwe.mitre.org/data/definitions/862.html)
- [OWASP Top 10:2025 A01 Broken Access Control](https://owasp.org/Top10/2025/A01_2025-Broken_Access_Control/)

## 13. Avoid accepting credentials over a listener without TLS

Credentials on a plaintext listener cross the network in the clear.

| Property              | Description |
|-----------------------|-------------|
| **Rule ID**           | ballerina/http:13 |
| **Rule Kind**         | Vulnerability |
| **CWE**               | [CWE-319](https://cwe.mitre.org/data/definitions/319.html) |
| **OWASP Top 10:2025** | [A04 Cryptographic Failures](https://owasp.org/Top10/2025/A04_2025-Cryptographic_Failures/) |

### 13.1. Why this is an issue?

A service that declares `auth` expects callers to present credentials. If the listener it is attached to has no `secureSocket`, those credentials travel unencrypted, where anyone on the path can read and replay them.

The rule reports only a listener that carries credentials. Flagging every listener without TLS would fire on nearly every service, most of them legitimately behind a gateway that terminates TLS. A listener whose construction cannot be resolved is also left alone, since reporting it would mean guessing that it has no TLS.

### 13.2. What is the potential impact?

Every credential presented to the service is recoverable from the network and can be replayed against it.

### 13.3. How can I fix this?

Give the listener a secure socket, or terminate TLS ahead of it and keep the plaintext listener unauthenticated.

**Non-compliant code:**

```ballerina
listener http:Listener plainListener = new (9090);

@http:ServiceConfig {
    auth: [{issuer: "wso2", audience: "ballerina", signatureConfig: {certFile: "/path/to/public.crt"}, scopes: ["admin"]}]
}
service /api on plainListener {
}
```

**Compliant code:**

```ballerina
listener http:Listener securedListener = new (9090, secureSocket = {
    key: {certFile: "/path/to/public.crt", keyFile: "/path/to/private.key"}
});

@http:ServiceConfig {
    auth: [{issuer: "wso2", audience: "ballerina", signatureConfig: {certFile: "/path/to/public.crt"}, scopes: ["admin"]}]
}
service /api on securedListener {
}
```

### 13.4. Additional Resources

- [CWE-319: Cleartext Transmission of Sensitive Information](https://cwe.mitre.org/data/definitions/319.html)
- [OWASP Top 10:2025 A04 Cryptographic Failures](https://owasp.org/Top10/2025/A04_2025-Cryptographic_Failures/)

## 14. Caller redirections should not be open to forging attacks

`Caller.redirect` is the second redirect sink in the module.

| Property              | Description |
|-----------------------|-------------|
| **Rule ID**           | ballerina/http:14 |
| **Rule Kind**         | Vulnerability |
| **CWE**               | [CWE-601](https://cwe.mitre.org/data/definitions/601.html) |
| **OWASP Top 10:2025** | [A01 Broken Access Control](https://owasp.org/Top10/2025/A01_2025-Broken_Access_Control/) |

### 14.1. Why this is an issue?

A caller-controlled redirect target lets an attacker send a user to a site of their choosing from a URL that begins on the trusted origin, which is what makes the resulting phishing page credible. Rule `ballerina/http:4` covers the `location` header of a status code response; this rule covers the explicit `Caller.redirect` API.

Like `ballerina/http:4`, it matches a resource parameter used directly at the sink, not one that has passed through a local variable.

### 14.2. What is the potential impact?

A link on the service's own domain sends the user to an attacker's site, carrying the trust the domain confers.

### 14.3. How can I fix this?

Redirect to a target the service chooses, or validate the caller's value against a set of permitted destinations.

**Non-compliant code:**

```ballerina
resource function get redirect(http:Caller caller, string target) returns error? {
    http:Response response = new;
    check caller->redirect(response, http:REDIRECT_FOUND_302, [target]);
}
```

**Compliant code:**

```ballerina
resource function get redirect(http:Caller caller, string target) returns error? {
    http:Response response = new;
    string destination = target == "docs" ? "https://example.com/docs" : "https://example.com/";
    check caller->redirect(response, http:REDIRECT_FOUND_302, [destination]);
}
```

### 14.4. Additional Resources

- [CWE-601: URL Redirection to Untrusted Site](https://cwe.mitre.org/data/definitions/601.html)
- [OWASP Top 10:2025 A01 Broken Access Control](https://owasp.org/Top10/2025/A01_2025-Broken_Access_Control/)

## 15. Avoid accepting request bodies of unlimited size

`maxEntityBodySize: -1` removes the ceiling on an incoming request body.

| Property              | Description |
|-----------------------|-------------|
| **Rule ID**           | ballerina/http:15 |
| **Rule Kind**         | Vulnerability |
| **CWE**               | [CWE-770](https://cwe.mitre.org/data/definitions/770.html) |
| **OWASP Top 10:2025** | [A06 Insecure Design](https://owasp.org/Top10/2025/A06_2025-Insecure_Design/) |

### 15.1. Why this is an issue?

With no ceiling, a single request can carry a body large enough to exhaust the service's memory. The rule reports an explicit `-1` only: the field also defaults to `-1`, so reporting every listener that leaves it alone would fire on all of them.

That default is worth noting on its own, since it means a listener gets the unbounded behaviour by saying nothing.

### 15.2. What is the potential impact?

One request can exhaust memory and take the service down, so a denial of service needs no volume of traffic behind it.

### 15.3. How can I fix this?

Set a limit that reflects the largest body the service is meant to accept.

**Non-compliant code:**

```ballerina
listener http:Listener httpListener = new (9090, requestLimits = {
    maxEntityBodySize: -1
});
```

**Compliant code:**

```ballerina
listener http:Listener httpListener = new (9090, requestLimits = {
    maxEntityBodySize: 1048576
});
```

### 15.4. Additional Resources

- [CWE-770: Allocation of Resources Without Limits or Throttling](https://cwe.mitre.org/data/definitions/770.html)
- [OWASP Top 10:2025 A06 Insecure Design](https://owasp.org/Top10/2025/A06_2025-Insecure_Design/)

## 16. Avoid allowing shared caches to store responses that require authentication

The `@http:Cache` annotation advertises a response as cacheable by shared caches unless told otherwise.

| Property              | Description |
|-----------------------|-------------|
| **Rule ID**           | ballerina/http:16 |
| **Rule Kind**         | Vulnerability |
| **CWE**               | [CWE-524](https://cwe.mitre.org/data/definitions/524.html), [CWE-525](https://cwe.mitre.org/data/definitions/525.html) |
| **OWASP Top 10:2025** | [A02 Security Misconfiguration](https://owasp.org/Top10/2025/A02_2025-Security_Misconfiguration/) |

### 16.1. Why this is an issue?

A response produced for one authenticated caller is specific to that caller. The annotation defaults to `must-revalidate, public, max-age=3600`, and `public` is an explicit statement that a proxy, gateway or CDN may store the response and serve it to somebody else.

The rule reports a resource that carries the annotation and requires authentication, unless the response is marked private or excluded from storage. Authentication is recognised where it is declared, on the resource's own `@http:ResourceConfig` or on the service's `@http:ServiceConfig`. A service that enforces authentication imperatively inside the resource body is out of scope, because establishing that from the syntax alone would be guesswork.

The insecure behaviour is the default, which is what makes this easy to introduce by accident.

### 16.2. What is the potential impact?

One user's data is served to another from an intermediary cache, without either request reaching the service.

### 16.3. How can I fix this?

Mark the response private, so only the requesting client's own cache may store it, or decline storage altogether.

**Non-compliant code:**

```ballerina
@http:ServiceConfig {
    auth: [{fileUserStoreConfig: {}, scopes: ["admin"]}]
}
service /secured on securedListener {
    resource function get profile() returns @http:Cache {maxAge: 3600} json {
        return {name: "user"};
    }
}
```

**Compliant code:**

```ballerina
@http:ServiceConfig {
    auth: [{fileUserStoreConfig: {}, scopes: ["admin"]}]
}
service /secured on securedListener {
    resource function get profile() returns @http:Cache {maxAge: 3600, isPrivate: true} json {
        return {name: "user"};
    }
}
```

### 16.4. Additional Resources

- [CWE-524: Use of Cache Containing Sensitive Information](https://cwe.mitre.org/data/definitions/524.html)
- [CWE-525: Use of Web Browser Cache Containing Sensitive Information](https://cwe.mitre.org/data/definitions/525.html)
- [OWASP Top 10:2025 A02 Security Misconfiguration](https://owasp.org/Top10/2025/A02_2025-Security_Misconfiguration/)
- [MDN: Cache-Control](https://developer.mozilla.org/en-US/docs/Web/HTTP/Headers/Cache-Control)

## 17. Avoid disclosing the server product version in the server response header

A `server` response header carrying a product version names the exact release that is running.

| Property              | Description |
|-----------------------|-------------|
| **Rule ID**           | ballerina/http:17 |
| **Rule Kind**         | Vulnerability |
| **CWE**               | [CWE-200](https://cwe.mitre.org/data/definitions/200.html) |
| **OWASP Top 10:2025** | [A02 Security Misconfiguration](https://owasp.org/Top10/2025/A02_2025-Security_Misconfiguration/) |

### 17.1. Why this is an issue?

A version in the `server` header tells an attacker which published vulnerabilities to try, and offers a client nothing in return.

Ballerina leaves the header unset by default, so the rule reports only where a value has been configured deliberately. A bare product name is not reported: it discloses far less than a version, and some deployments need it for routing or diagnostics. The rule looks for a version token of the form `1.2` in a string literal, so a value assembled at runtime is not examined.

### 17.2. What is the potential impact?

Reconnaissance is reduced to reading one response header, which narrows an attacker's search to vulnerabilities known to affect that release.

### 17.3. How can I fix this?

Leave the header unset, or use a name that carries no version.

**Non-compliant code:**

```ballerina
listener http:Listener versionedListener = new (9090, server = "ballerina/2201.13.5");
```

**Compliant code:**

```ballerina
listener http:Listener defaultListener = new (9090);

listener http:Listener namedListener = new (9091, server = "gateway");
```

### 17.4. Additional Resources

- [CWE-200: Exposure of Sensitive Information to an Unauthorized Actor](https://cwe.mitre.org/data/definitions/200.html)
- [OWASP Top 10:2025 A02 Security Misconfiguration](https://owasp.org/Top10/2025/A02_2025-Security_Misconfiguration/)
- [OWASP Secure Headers Project](https://owasp.org/www-project-secure-headers/)

## 18. Avoid serving authenticated responses from a cache without revalidation

`mustRevalidate: false` removes the check a cache makes before serving a stored copy that has gone stale.

| Property              | Description |
|-----------------------|-------------|
| **Rule ID**           | ballerina/http:18 |
| **Rule Kind**         | Vulnerability |
| **CWE**               | [CWE-524](https://cwe.mitre.org/data/definitions/524.html) |
| **OWASP Top 10:2025** | [A01 Broken Access Control](https://owasp.org/Top10/2025/A01_2025-Broken_Access_Control/) |

### 18.1. Why this is an issue?

`mustRevalidate` defaults to `true`, which tells a cache to check back with the service before serving a stale entry. Turning it off on an authenticated endpoint means access revocation stops taking effect promptly: a caller whose account has been disabled, whose session has ended or whose scopes have been reduced keeps receiving the stored response, because nothing goes back to the service to discover that anything changed. The window is `maxAge`, which itself defaults to an hour.

The rule reports an explicit `false` only. Leaving the field out keeps the secure default, and a value that is not a literal cannot be resolved without guessing.

### 18.2. What is the potential impact?

Revoked access continues to work for as long as the cached entry lives.

### 18.3. How can I fix this?

Leave revalidation at its default, or set it explicitly where the intent should be visible in the code.

**Non-compliant code:**

```ballerina
resource function get profile() returns @http:Cache {isPrivate: true, mustRevalidate: false} json {
    return {name: "user"};
}
```

**Compliant code:**

```ballerina
resource function get profile() returns @http:Cache {isPrivate: true} json {
    return {name: "user"};
}
```

### 18.4. Additional Resources

- [CWE-524: Use of Cache Containing Sensitive Information](https://cwe.mitre.org/data/definitions/524.html)
- [OWASP Top 10:2025 A01 Broken Access Control](https://owasp.org/Top10/2025/A01_2025-Broken_Access_Control/)
- [MDN: Cache-Control must-revalidate](https://developer.mozilla.org/en-US/docs/Web/HTTP/Headers/Cache-Control#must-revalidate)

## 19. Avoid sharing a client response cache across callers when credentials are configured

`cache.isShared: true` on a client that also configures `auth` declares a shared cache for responses fetched with credentials.

| Property              | Description |
|-----------------------|-------------|
| **Rule ID**           | ballerina/http:19 |
| **Rule Kind**         | Vulnerability |
| **CWE**               | [CWE-524](https://cwe.mitre.org/data/definitions/524.html) |
| **OWASP Top 10:2025** | [A02 Security Misconfiguration](https://owasp.org/Top10/2025/A02_2025-Security_Misconfiguration/) |

### 19.1. Why this is an issue?

An `http:Client` caches responses by default, and `cache.isShared` declares whether that cache holds responses for a single identity or on behalf of many. Where the client also carries `auth`, every response it stores was fetched with those credentials and belongs to the identity they represent. Declaring the cache shared tells the caching layer it may return those responses in contexts they were not fetched for, and honours directives such as `s-maxage` that are meant for proxies rather than for a caller's own cache.

### 19.2. What is the potential impact?

A response fetched for one identity is returned for another.

### 19.3. How can I fix this?

Keep the cache private to the identity the client authenticates as, which is the default, and reserve a shared cache for clients that send no credentials.

**Non-compliant code:**

```ballerina
final http:Client securedClient = check new ("https://api.example.com",
    auth = {username: "admin", password: "secret"},
    cache = {isShared: true}
);
```

**Compliant code:**

```ballerina
final http:Client securedClient = check new ("https://api.example.com",
    auth = {username: "admin", password: "secret"}
);

final http:Client anonymousClient = check new ("https://api.example.com",
    cache = {isShared: true}
);
```

### 19.4. Additional Resources

- [CWE-524: Use of Cache Containing Sensitive Information](https://cwe.mitre.org/data/definitions/524.html)
- [OWASP Top 10:2025 A02 Security Misconfiguration](https://owasp.org/Top10/2025/A02_2025-Security_Misconfiguration/)
- [MDN: Private and shared caches](https://developer.mozilla.org/en-US/docs/Web/HTTP/Caching)
