import ballerina/http;

configurable int port = ?;
configurable string certFile = ?;
configurable string keyFile = ?;

final http:ListenerSecureSocket & readonly secureSocket = {key: {certFile, keyFile}};

listener http:Listener controlListener = new (port);
listener http:Listener http1Listener = new (port + 1, httpVersion = http:HTTP_1_1, secureSocket = secureSocket);
listener http:Listener http2Listener = new (port + 2, secureSocket = secureSocket);

service / on http1Listener, http2Listener {

    isolated resource function get .() returns string => "hello";
}

service /call on controlListener {

    // Calls an HTTPS server from this JVM.
    isolated resource function get [int targetPort](http:HttpVersion httpVersion) returns string|error {
        http:Client 'client = check new (string `https://localhost:${targetPort}`, httpVersion = httpVersion,
            secureSocket = {cert: certFile}, retryConfig = {count: 0, interval: 1});
        return 'client->get("/");
    }
}
