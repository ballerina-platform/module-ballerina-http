/*
 * Copyright (c) 2015, WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and limitations under the License.
 */

package io.ballerina.stdlib.http.transport.contractimpl.common;

import io.ballerina.stdlib.http.api.HttpUtil;
import io.ballerina.stdlib.http.transport.contract.Constants;
import io.ballerina.stdlib.http.transport.contract.HttpResponseFuture;
import io.ballerina.stdlib.http.transport.contract.config.ChunkConfig;
import io.ballerina.stdlib.http.transport.contract.config.ForwardedExtensionConfig;
import io.ballerina.stdlib.http.transport.contract.config.KeepAliveConfig;
import io.ballerina.stdlib.http.transport.contract.config.ProxyServerConfiguration;
import io.ballerina.stdlib.http.transport.contract.config.SenderConfiguration;
import io.ballerina.stdlib.http.transport.contract.exceptions.ConfigurationException;
import io.ballerina.stdlib.http.transport.contractimpl.Http2OutboundRespListener;
import io.ballerina.stdlib.http.transport.contractimpl.common.ssl.SSLConfig;
import io.ballerina.stdlib.http.transport.contractimpl.common.ssl.SSLHandlerFactory;
import io.ballerina.stdlib.http.transport.contractimpl.listener.HttpTraceLoggingHandler;
import io.ballerina.stdlib.http.transport.contractimpl.listener.SourceHandler;
import io.ballerina.stdlib.http.transport.contractimpl.listener.http2.Http2SourceHandler;
import io.ballerina.stdlib.http.transport.contractimpl.sender.CertificateValidationHandler;
import io.ballerina.stdlib.http.transport.contractimpl.sender.ForwardedHeaderUpdater;
import io.ballerina.stdlib.http.transport.contractimpl.sender.OCSPStaplingHandler;
import io.ballerina.stdlib.http.transport.message.DefaultBackPressureListener;
import io.ballerina.stdlib.http.transport.message.DefaultListener;
import io.ballerina.stdlib.http.transport.message.Http2InboundContentListener;
import io.ballerina.stdlib.http.transport.message.Http2PassthroughBackPressureListener;
import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.ballerina.stdlib.http.transport.message.HttpCarbonRequest;
import io.ballerina.stdlib.http.transport.message.HttpCarbonResponse;
import io.ballerina.stdlib.http.transport.message.Listener;
import io.ballerina.stdlib.http.transport.message.PassthroughBackPressureListener;
import io.ballerina.stdlib.http.transport.message.PooledDataStreamerFactory;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.socket.SocketChannel;
import io.netty.handler.codec.base64.Base64;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.DefaultHttpResponse;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpMessage;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.handler.codec.http2.Http2CodecUtil;
import io.netty.handler.codec.http2.Http2Connection;
import io.netty.handler.codec.http2.Http2Exception;
import io.netty.handler.codec.http2.Http2Headers;
import io.netty.handler.codec.http2.Http2LocalFlowController;
import io.netty.handler.codec.http2.Http2Stream;
import io.netty.handler.codec.http2.HttpConversionUtil;
import io.netty.handler.ssl.ApplicationProtocolConfig;
import io.netty.handler.ssl.ApplicationProtocolNames;
import io.netty.handler.ssl.ReferenceCountedOpenSslContext;
import io.netty.handler.ssl.ReferenceCountedOpenSslEngine;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.SslHandler;
import io.netty.handler.ssl.SslProvider;
import io.netty.handler.ssl.util.InsecureTrustManagerFactory;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.util.AsciiString;
import io.netty.util.CharsetUtil;
import io.netty.util.concurrent.Ticker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.channels.ClosedChannelException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.security.UnrecoverableKeyException;
import java.security.cert.Certificate;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateNotYetValidException;
import java.security.cert.X509Certificate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLPeerUnverifiedException;

import static io.ballerina.stdlib.http.transport.contract.Constants.BASE_64_ENCODED_CERT;
import static io.ballerina.stdlib.http.transport.contract.Constants.COLON;
import static io.ballerina.stdlib.http.transport.contract.Constants.HEADER_VAL_100_CONTINUE;
import static io.ballerina.stdlib.http.transport.contract.Constants.HTTP_HOST;
import static io.ballerina.stdlib.http.transport.contract.Constants.HTTP_PORT;
import static io.ballerina.stdlib.http.transport.contract.Constants.HTTP_SCHEME;
import static io.ballerina.stdlib.http.transport.contract.Constants.IS_PROXY_ENABLED;
import static io.ballerina.stdlib.http.transport.contract.Constants.MUTUAL_SSL_DISABLED;
import static io.ballerina.stdlib.http.transport.contract.Constants.MUTUAL_SSL_FAILED;
import static io.ballerina.stdlib.http.transport.contract.Constants.MUTUAL_SSL_HANDSHAKE_RESULT;
import static io.ballerina.stdlib.http.transport.contract.Constants.MUTUAL_SSL_PASSED;
import static io.ballerina.stdlib.http.transport.contract.Constants.OK_200;
import static io.ballerina.stdlib.http.transport.contract.Constants.OUTBOUND_ACCESS_LOG_MESSAGES;
import static io.ballerina.stdlib.http.transport.contract.Constants.PROTOCOL;
import static io.ballerina.stdlib.http.transport.contract.Constants.REMOTE_CLIENT_CLOSED_WHILE_WRITING_OUTBOUND_RESPONSE_HEADERS;
import static io.ballerina.stdlib.http.transport.contract.Constants.TO;
import static io.ballerina.stdlib.http.transport.contract.Constants.URL_AUTHORITY;
import static io.ballerina.stdlib.http.transport.contract.config.KeepAliveConfig.ALWAYS;
import static io.ballerina.stdlib.http.transport.contract.config.KeepAliveConfig.AUTO;
import static io.netty.handler.codec.http.HttpHeaderNames.TRAILER;

/**
 * Includes utility methods for creating http requests and responses and their related properties.
 */
public class Util {

    private Util() {
        //Hides implicit public constructor.
    }

    private static final Logger LOG = LoggerFactory.getLogger(Util.class);
    private static final List<String> HTTP_CODEC_HANDLER_NAMES = List.of(Constants.HTTP_CLIENT_CODEC,
            Constants.HTTP_DECODER, Constants.HTTP_SERVER_CODEC);
    public static final String HTTP_1_1 = "http/1.1";
    public static final int ENTITY_WAIT_GRACE_MILLIS = 5000;
    private static final float EPSILON = 0.00001f;

    // Default for the maxBackPressureStallTime configurable, in seconds; negative excuses back-pressure
    // indefinitely, zero excuses none of it.
    public static final double DEFAULT_MAX_BACK_PRESSURE_STALL_TIME = 300;

    private static volatile long maxBackPressureStallTimeNanos =
            (long) (DEFAULT_MAX_BACK_PRESSURE_STALL_TIME * 1_000_000_000L);

    private static String getStringValue(HttpCarbonMessage msg, String key, String defaultValue) {
        String value = (String) msg.getProperty(key);
        if (value == null) {
            return defaultValue;
        }

        return value;
    }

    private static int getIntValue(HttpCarbonMessage msg) {
        Integer value = msg.getHttpStatusCode();
        if (value == null) {
            return OK_200;
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    public static HttpResponse createHttpResponse(HttpCarbonMessage outboundResponseMsg, String inboundReqHttpVersion,
                                                  String serverName, boolean keepAlive) {

        HttpVersion httpVersion = new HttpVersion(Constants.HTTP_VERSION_PREFIX + inboundReqHttpVersion, true);
        HttpResponseStatus httpResponseStatus = getHttpResponseStatus(outboundResponseMsg);
        HttpResponse outboundNettyResponse = new DefaultHttpResponse(httpVersion, httpResponseStatus);

        setOutboundRespHeaders(outboundResponseMsg, inboundReqHttpVersion, serverName, keepAlive,
                outboundNettyResponse);

        return outboundNettyResponse;
    }

    public static HttpResponse createFullHttpResponse(HttpCarbonMessage outboundResponseMsg,
            String inboundReqHttpVersion, String serverName, boolean keepAlive, ByteBuf fullContent) {

        HttpVersion httpVersion = new HttpVersion(Constants.HTTP_VERSION_PREFIX + inboundReqHttpVersion, true);
        HttpResponseStatus httpResponseStatus = getHttpResponseStatus(outboundResponseMsg);
        HttpResponse outboundNettyResponse =
                new DefaultFullHttpResponse(httpVersion, httpResponseStatus, fullContent);

        setOutboundRespHeaders(outboundResponseMsg, inboundReqHttpVersion, serverName, keepAlive,
                outboundNettyResponse);

        return outboundNettyResponse;
    }

    private static void setOutboundRespHeaders(HttpCarbonMessage outboundResponseMsg, String inboundReqHttpVersion,
                                               String serverName, boolean keepAlive,
                                               HttpResponse outboundNettyResponse) {
        if (!keepAlive && (Float.valueOf(inboundReqHttpVersion) >= Constants.HTTP_1_1)) {
            outboundResponseMsg.setHeader(HttpHeaderNames.CONNECTION.toString(), Constants.CONNECTION_CLOSE);
        } else if (keepAlive && (Float.valueOf(inboundReqHttpVersion) < Constants.HTTP_1_1)) {
            outboundResponseMsg.setHeader(HttpHeaderNames.CONNECTION.toString(), Constants.CONNECTION_KEEP_ALIVE);
        } else if (Math.abs(Float.valueOf(inboundReqHttpVersion) - Constants.HTTP_1_1) < EPSILON
                && HttpUtil.hasEventStreamContentType(outboundResponseMsg)) {
            outboundResponseMsg.setHeader(HttpHeaderNames.CONNECTION.toString(), Constants.CONNECTION_KEEP_ALIVE);
        } else {
            outboundResponseMsg.removeHeader(HttpHeaderNames.CONNECTION.toString());
        }

        if (outboundResponseMsg.getHeader(HttpHeaderNames.SERVER.toString()) == null) {
            outboundResponseMsg.setHeader(HttpHeaderNames.SERVER.toString(), serverName);
        }

        if (outboundResponseMsg.getHeader(HttpHeaderNames.DATE.toString()) == null) {
            outboundResponseMsg.setHeader(HttpHeaderNames.DATE.toString(),
                                          ZonedDateTime.now().format(DateTimeFormatter.RFC_1123_DATE_TIME));
        }

        outboundNettyResponse.headers().add(outboundResponseMsg.getHeaders());
    }

    public static HttpResponseStatus getHttpResponseStatus(HttpCarbonMessage msg) {
        int statusCode = Util.getIntValue(msg);
        String reasonPhrase = Util.getStringValue(msg, Constants.HTTP_REASON_PHRASE,
                HttpResponseStatus.valueOf(statusCode).reasonPhrase());
        return new HttpResponseStatus(statusCode, reasonPhrase);
    }

    @SuppressWarnings("unchecked")
    public static HttpRequest createHttpRequest(HttpCarbonMessage outboundRequestMsg) {
        HttpMethod httpMethod = getHttpMethod(outboundRequestMsg);
        HttpVersion httpVersion = getHttpVersion(outboundRequestMsg);
        String requestPath = getRequestPath(outboundRequestMsg);
        HttpRequest outboundNettyRequest = new DefaultHttpRequest(httpVersion, httpMethod,
                (String) outboundRequestMsg.getProperty(TO));
        outboundNettyRequest.setMethod(httpMethod);
        outboundNettyRequest.setProtocolVersion(httpVersion);
        outboundNettyRequest.setUri(requestPath);
        outboundNettyRequest.headers().add(outboundRequestMsg.getHeaders());

        return outboundNettyRequest;
    }

    private static String getRequestPath(HttpCarbonMessage outboundRequestMsg) {
        if (outboundRequestMsg.getProperty(TO) == null) {
            outboundRequestMsg.setProperty(TO, "");
        }
        // Return absolute url if proxy is enabled
        if (outboundRequestMsg.getProperty(IS_PROXY_ENABLED) != null && (boolean) outboundRequestMsg
                .getProperty(IS_PROXY_ENABLED) && outboundRequestMsg.getProperty(PROTOCOL).equals(HTTP_SCHEME)) {
            return outboundRequestMsg.getProperty(PROTOCOL) + URL_AUTHORITY
                    + outboundRequestMsg.getProperty(HTTP_HOST) + COLON
                    + outboundRequestMsg.getProperty(HTTP_PORT)
                    + outboundRequestMsg.getProperty(TO);
        }
        return (String) outboundRequestMsg.getProperty(TO);
    }

    private static HttpVersion getHttpVersion(HttpCarbonMessage outboundRequestMsg) {
        HttpVersion httpVersion;
        if (null != outboundRequestMsg.getHttpVersion()) {
            httpVersion = new HttpVersion(Constants.HTTP_VERSION_PREFIX
                    + outboundRequestMsg.getHttpVersion(), true);
        } else {
            httpVersion = new HttpVersion(Constants.DEFAULT_VERSION_HTTP_1_1, true);
        }
        return httpVersion;
    }

    private static HttpMethod getHttpMethod(HttpCarbonMessage outboundRequestMsg) {
        HttpMethod httpMethod;
        if (null != outboundRequestMsg.getHttpMethod()) {
            httpMethod = new HttpMethod(outboundRequestMsg.getHttpMethod());
        } else {
            httpMethod = new HttpMethod(Constants.HTTP_POST_METHOD);
        }
        return httpMethod;
    }

    public static void setupChunkedRequest(HttpCarbonMessage httpOutboundRequest) {
        httpOutboundRequest.removeHeader(HttpHeaderNames.CONTENT_LENGTH.toString());
        if (httpOutboundRequest.getHeader(HttpHeaderNames.TRANSFER_ENCODING.toString()) == null) {
            httpOutboundRequest.setHeader(HttpHeaderNames.TRANSFER_ENCODING.toString(), Constants.CHUNKED);
        }
    }

    /**
     * Creates a {@link HttpRequest} using a {@link Http2Headers} received over a particular HTTP/2 stream.
     *
     * @param http2Headers the Http2Headers received over a HTTP/2 stream
     * @param streamId     the stream id
     * @return the HttpRequest formed using the HttpHeaders
     * @throws Http2Exception if an error occurs while converting headers from HTTP/2 to HTTP
     */
    public static HttpRequest createHttpRequestFromHttp2Headers(Http2Headers http2Headers, int streamId)
            throws Http2Exception {
        String method = Constants.HTTP_GET_METHOD;
        if (http2Headers.method() != null) {
            method = http2Headers.get(Constants.HTTP2_METHOD).toString();
        }
        String path = Constants.DEFAULT_BASE_PATH;
        if (http2Headers.path() != null) {
            path = http2Headers.get(Constants.HTTP2_PATH).toString();
        }

        HttpVersion version = new HttpVersion(Constants.HTTP_VERSION_2_0, true);

        // Construct new HTTP Carbon Request
        HttpRequest httpRequest = new DefaultHttpRequest(version, HttpMethod.valueOf(method), path);
        // Convert Http2Headers to HttpHeaders
        HttpConversionUtil.addHttp2ToHttpHeaders(
                streamId, http2Headers, httpRequest.headers(), version, false, true);
        CharSequence trailerHeaderValue = http2Headers.get(TRAILER.toString());
        if (trailerHeaderValue != null) {
            httpRequest.headers().add(TRAILER.toString(), trailerHeaderValue.toString());
        }
        return httpRequest;
    }

    public static void setupContentLengthRequest(HttpCarbonMessage httpOutboundRequest, long contentLength) {
        removeContentLengthAndTransferEncodingHeaders(httpOutboundRequest);
        httpOutboundRequest.setHeader(HttpHeaderNames.CONTENT_LENGTH.toString(), String.valueOf(contentLength));
    }

    public static boolean checkContentLengthAndTransferEncodingHeaderAllowance(HttpCarbonMessage httpOutboundRequest) {
        HttpMethod method = getHttpMethod(httpOutboundRequest);
        if (httpOutboundRequest.getProperty(Constants.NO_ENTITY_BODY) == null) {
            return true;
        }
        boolean nonEntityBodyRequest = (boolean) httpOutboundRequest.getProperty(Constants.NO_ENTITY_BODY);
        if (nonEntityBodyRequest && (HttpMethod.GET.equals(method)
                || HttpMethod.HEAD.equals(method) || HttpMethod.OPTIONS.equals(method))) {
            removeContentLengthAndTransferEncodingHeaders(httpOutboundRequest);
            return false;
        }
        return true;
    }

    private static void removeContentLengthAndTransferEncodingHeaders(HttpCarbonMessage httpOutboundRequest) {
        httpOutboundRequest.removeHeader(HttpHeaderNames.TRANSFER_ENCODING.toString());
        httpOutboundRequest.removeHeader(HttpHeaderNames.CONTENT_LENGTH.toString());
    }

    /**
     * Returns the status of chunking compatibility with http version.
     *
     * @param httpVersion http version string.
     * @return  boolean value of status.
     */
    public static boolean isVersionCompatibleForChunking(String httpVersion) {
        return Float.valueOf(httpVersion) >= Constants.HTTP_1_1;
    }

    /**
     * Returns whether to enforce chunking on HTTP 1.0 requests.
     *
     * @param chunkConfig Chunking configuration.
     * @param httpVersion http version string.
     * @return true if chunking should be enforced else false.
     */
    public static boolean shouldEnforceChunkingforHttpOneZero(ChunkConfig chunkConfig, String httpVersion) {
        return chunkConfig == ChunkConfig.ALWAYS && Float.valueOf(httpVersion) >= Constants.HTTP_1_0;
    }

    /**
     * Configure outbound HTTP pipeline for SSL configuration.
     *
     * @param socketChannel Socket channel of outbound connection
     * @param sslConfig     {@link SSLConfig}
     * @param host          host of the connection
     * @param port          port of the connection
     * @return the {@link SSLEngine} which enables secure communication
     * @throws SSLException if any error occurs in the SSL connection
     */
    public static SSLEngine configureHttpPipelineForSSL(SocketChannel socketChannel, String host, int port,
                                                        SSLConfig sslConfig) {
        LOG.debug("adding ssl handler");
        SSLEngine sslEngine = null;
        SslHandler sslHandler;
        ChannelPipeline pipeline = socketChannel.pipeline();
        if (sslConfig.isOcspStaplingEnabled()) {
            ReferenceCountedOpenSslContext referenceCountedOpenSslContext =
                    sslConfig.getReferenceCountedOpenSslContext();
            if (referenceCountedOpenSslContext != null) {
                sslHandler = referenceCountedOpenSslContext.newHandler(socketChannel.alloc());
                sslEngine = sslHandler.engine();
                configureSslHandler(sslConfig, sslHandler);
                socketChannel.pipeline().addLast(sslHandler);
                socketChannel.pipeline().addLast(new OCSPStaplingHandler((ReferenceCountedOpenSslEngine) sslEngine));
            }
        } else {
            if (sslConfig.isDisableSsl()) {
                sslEngine = createInsecureSslEngine(socketChannel, sslConfig, host, port);
            } else {
                if (sslConfig.getTrustStore() != null) {
                    sslEngine = instantiateAndConfigSSL(sslConfig, host, port,
                            sslConfig.isHostNameVerificationEnabled(), sslConfig.getSslHandlerFactory());
                } else {
                    sslEngine = getSslEngineForCerts(socketChannel, host, port, sslConfig,
                            sslConfig.getSslHandlerFactory());
                }
            }
            sslHandler = new SslHandler(sslEngine);
            configureSslHandler(sslConfig, sslHandler);
            pipeline.addLast(Constants.SSL_HANDLER, sslHandler);
            if (sslConfig.isValidateCertEnabled()) {
                pipeline.addLast(Constants.HTTP_CERT_VALIDATION_HANDLER, new CertificateValidationHandler(
                        sslEngine, sslConfig.getCacheValidityPeriod(), sslConfig.getCacheSize()));
            }
        }
        return sslEngine;
    }

    private static SSLEngine getSslEngineForCerts(SocketChannel socketChannel, String host, int port,
            SSLConfig sslConfig, SSLHandlerFactory sslHandlerFactory) {
        SslContext sslContext = sslConfig.getSslContext();
        SslHandler sslHandler = sslContext.newHandler(socketChannel.alloc(), host, port);
        SSLEngine sslEngine = sslHandler.engine();
        sslHandlerFactory.addCommonConfigs(sslEngine);
        configureSniServerName(sslConfig, host, sslHandlerFactory, sslEngine);
        if (sslConfig.isHostNameVerificationEnabled()) {
            setHostNameVerfication(sslEngine);
        }
        return sslEngine;
    }

    private static SSLEngine createInsecureSslEngine(SocketChannel socketChannel, SSLConfig sslConfig, String host,
                                                     int port) {
        SslContext sslContext = sslConfig.getSslContext();
        SslHandler sslHandler = sslContext.newHandler(socketChannel.alloc(), host, port);
        return sslHandler.engine();
    }

    /**
     * Creates an insecure ssl engine for clients connecting over HTTP2.
     *
     * @return insecure ssl context
     * @throws IOException if the keystore cannot be read
     * @throws NoSuchAlgorithmException if the key manager algorithm is unavailable
     * @throws KeyStoreException if the keystore cannot be initialized with the given key
     * @throws UnrecoverableKeyException if the key cannot be recovered
     * @throws IOException if the SSL context build fails (includes {@link SSLException})
     */
    public static SslContext createInsecureSslEngineForHttp2(SSLConfig sslConfig) throws IOException,
            NoSuchAlgorithmException, KeyStoreException, UnrecoverableKeyException {
        SslContextBuilder sslContextBuilder;
        if (sslConfig.getKeyStore() != null && sslConfig.getKeyStorePass() != null) {
            KeyStore ks = getKeyStore(sslConfig);
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, sslConfig.getCertPass() != null ?
                    sslConfig.getCertPass().toCharArray() :
                    sslConfig.getKeyStorePass().toCharArray());
            sslContextBuilder = SslContextBuilder.forClient().sslProvider(SslProvider.OPENSSL)
                    .trustManager(InsecureTrustManagerFactory.INSTANCE)
                    .keyManager(kmf);
        } else if (sslConfig.getClientKeyFile() != null && sslConfig.getClientCertificates() != null) {
            String keyPassword = sslConfig.getClientKeyPassword();
            sslContextBuilder = SslContextBuilder.forClient().sslProvider(SslProvider.OPENSSL)
                    .keyManager(sslConfig.getClientCertificates(), sslConfig.getClientKeyFile(), keyPassword)
                    .trustManager(InsecureTrustManagerFactory.INSTANCE);
        } else {
            sslContextBuilder = SslContextBuilder.forClient().sslProvider(SslProvider.OPENSSL)
                    .trustManager(InsecureTrustManagerFactory.INSTANCE);
        }
        sslContextBuilder.applicationProtocolConfig(
                new ApplicationProtocolConfig(ApplicationProtocolConfig.Protocol.ALPN,
                        ApplicationProtocolConfig.SelectorFailureBehavior.NO_ADVERTISE,
                        ApplicationProtocolConfig.SelectedListenerFailureBehavior.ACCEPT,
                        ApplicationProtocolNames.HTTP_2, ApplicationProtocolNames.HTTP_1_1));
        return sslContextBuilder.build();
    }

    public static SslContext createInsecureSslEngineForHttp(SSLConfig sslConfig) throws IOException,
            NoSuchAlgorithmException, KeyStoreException, UnrecoverableKeyException {
        if (sslConfig.getKeyStore() != null && sslConfig.getKeyStorePass() != null) {
            KeyStore ks = getKeyStore(sslConfig);
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, sslConfig.getCertPass() != null ?
                    sslConfig.getCertPass().toCharArray() :
                    sslConfig.getKeyStorePass().toCharArray());
            return SslContextBuilder.forClient().sslProvider(SslProvider.JDK)
                    .trustManager(InsecureTrustManagerFactory.INSTANCE)
                    .keyManager(kmf)
                    .build();
        } else if (sslConfig.getClientKeyFile() != null && sslConfig.getClientCertificates() != null) {
            String keyPassword = sslConfig.getClientKeyPassword();
            return SslContextBuilder.forClient().sslProvider(SslProvider.JDK)
                    .keyManager(sslConfig.getClientCertificates(), sslConfig.getClientKeyFile(), keyPassword)
                    .trustManager(InsecureTrustManagerFactory.INSTANCE).build();
        } else {
            return SslContextBuilder.forClient().sslProvider(SslProvider.JDK)
                    .trustManager(InsecureTrustManagerFactory.INSTANCE).build();
        }
    }

    public static KeyStore getKeyStore(SSLConfig sslConfig) throws IOException {
        String tlsStoreType = sslConfig.getTLSStoreType();
        try (InputStream is = new FileInputStream(sslConfig.getKeyStore())) {
            KeyStore ks = KeyStore.getInstance(tlsStoreType);
            ks.load(is, sslConfig.getKeyStorePass().toCharArray());
            return ks;
        } catch (CertificateException | NoSuchAlgorithmException | KeyStoreException e) {
            throw new IOException(e);
        }
    }

    /**
     * Set configurations to create ssl engine.
     *
     * @param sslConfig ssl related configurations
     * @param host host of the connection
     * @param port port of the connection
     * @param hostNameVerificationEnabled true if host name verification is enabled
     * @param sslHandlerFactory an instance of sslHandlerFactory
     * @return ssl engine
     */
    private static SSLEngine instantiateAndConfigSSL(SSLConfig sslConfig, String host, int port,
            boolean hostNameVerificationEnabled, SSLHandlerFactory sslHandlerFactory) {
        // set the pipeline factory, which creates the pipeline for each newly created channels
        SSLEngine sslEngine = null;
        if (sslConfig != null) {
            sslEngine = sslHandlerFactory.buildClientSSLEngine(host, port);
            sslEngine.setUseClientMode(true);
            configureSniServerName(sslConfig, host, sslHandlerFactory, sslEngine);
            if (hostNameVerificationEnabled) {
                sslHandlerFactory.setHostNameVerfication(sslEngine);
            }
        }
        return sslEngine;
    }

    private static void configureSniServerName(SSLConfig sslConfig, String host, SSLHandlerFactory sslHandlerFactory,
                                               SSLEngine sslEngine) {
        sslHandlerFactory.setSNIServerNames(sslEngine,
                sslConfig.getSniHostName() != null ? sslConfig.getSniHostName() : host);
    }

    /**
     * Get integer type property value from a property map.
     * <p>
     * If {@code properties} is null or property value is null, default value is returned
     *
     * @param properties map of properties
     * @param key        property name
     * @param defaultVal default value of the property
     * @return integer value of the property,
     */
    public static int getIntProperty(Map<String, Object> properties, String key, int defaultVal) {

        if (properties == null) {
            return defaultVal;
        }

        Object propertyVal = properties.get(key);

        if (propertyVal == null) {
            return defaultVal;
        }

        if (!(propertyVal instanceof Integer)) {
            throw new IllegalArgumentException("Property : " + key + " must be an integer");
        }

        return (Integer) propertyVal;
    }


    /**
     * Get string type property value from a property map.
     * <p>
     * If {@code properties} is null or property value is null, default value is returned
     *
     * @param properties map of properties
     * @param key        property name
     * @param defaultVal default value of the property
     * @return integer value of the property,
     */
    public static String getStringProperty(Map<String, Object> properties, String key, String defaultVal) {

        if (properties == null) {
            return defaultVal;
        }

        Object propertyVal = properties.get(key);

        if (propertyVal == null) {
            return defaultVal;
        }

        if (!(propertyVal instanceof String)) {
            throw new IllegalArgumentException("Property : " + key + " must be a string");
        }

        return (String) propertyVal;
    }


    /**
     * Get boolean type property value from a property map.
     * <p>
     * If {@code properties} is null or property value is null, default value is returned
     *
     * @param properties map of properties
     * @param key        property name
     * @param defaultVal default value of the property
     * @return integer value of the property,
     */
    public static Boolean getBooleanProperty(Map<String, Object> properties, String key, boolean defaultVal) {

        if (properties == null) {
            return defaultVal;
        }

        Object propertyVal = properties.get(key);

        if (propertyVal == null) {
            return defaultVal;
        }

        if (!(propertyVal instanceof Boolean)) {
            throw new IllegalArgumentException("Property : " + key + " must be a boolean");
        }

        return (Boolean) propertyVal;
    }

    /**
     * Get long type property value from a property map.
     * <p>
     * If {@code properties} is null or property value is null, default value is returned
     *
     * @param properties map of properties
     * @param key        property name
     * @param defaultVal default value of the property
     * @return integer value of the property,
     */
    public static Long getLongProperty(Map<String, Object> properties, String key, long defaultVal) {

        if (properties == null) {
            return defaultVal;
        }

        Object propertyVal = properties.get(key);

        if (propertyVal == null) {
            return defaultVal;
        }

        if (!(propertyVal instanceof Long)) {
            throw new IllegalArgumentException("Property : " + key + " must be a long");
        }

        return (Long) propertyVal;
    }

    //TODO Below code segment is directly copied from kernel. Once kernel Utils been moved as a separate dependency
    //Need to remove below part and use that.
    private static final Pattern varPattern = Pattern.compile("\\$\\{([^}]*)}");

    /**
     * Replace system property holders in the property values.
     * e.g. Replace ${carbon.home} with value of the carbon.home system property.
     *
     * @param value string value to substitute
     * @return String substituted string
     */
    public static String substituteVariables(String value) {
        Matcher matcher = varPattern.matcher(value);
        boolean found = matcher.find();
        if (!found) {
            return value;
        }
        StringBuffer sb = new StringBuffer();
        do {
            String sysPropKey = matcher.group(1);
            String sysPropValue = getSystemVariableValue(sysPropKey, null);
            if (sysPropValue == null || sysPropValue.length() == 0) {
                throw new IllegalStateException("System property " + sysPropKey + " is not specified");
            }
            // Due to reported bug under CARBON-14746
            sysPropValue = sysPropValue.replace("\\", "\\\\");
            matcher.appendReplacement(sb, sysPropValue);
        } while (matcher.find());
        matcher.appendTail(sb);
        return sb.toString();
    }

    /**
     * A utility which allows reading variables from the environment or System properties.
     * If the variable in available in the environment as well as a System property, the System property takes
     * precedence.
     *
     * @param variableName System/environment variable name
     * @param defaultValue default value to be returned if the specified system variable is not specified.
     * @return value of the system/environment variable
     */
    private static String getSystemVariableValue(String variableName, String defaultValue) {
        String value;
        if (System.getProperty(variableName) != null) {
            value = System.getProperty(variableName);
        } else if (System.getenv(variableName) != null) {
            value = System.getenv(variableName);
        } else {
            value = defaultValue;
        }
        return value;
    }

    /**
     * Create ID for server connector.
     *
     * @param host host of the channel.
     * @param port port of the channel.
     * @return constructed ID for server connector.
     */
    public static String createServerConnectorID(String host, int port) {
        return host + ":" + port;
    }

    /**
     * Reset channel attributes.
     *
     * @param ctx Channel handler context
     */
    public static void resetChannelAttributes(ChannelHandlerContext ctx) {
        ctx.channel().attr(Constants.RESPONSE_FUTURE_OF_ORIGINAL_CHANNEL).set(null);
        ctx.channel().attr(Constants.ORIGINAL_REQUEST).set(null);
        ctx.channel().attr(Constants.REDIRECT_COUNT).set(null);
        ctx.channel().attr(Constants.RESOLVED_REQUESTED_URI_ATTR).set(null);
        ctx.channel().attr(Constants.ORIGINAL_CHANNEL_START_TIME).set(null);
        ctx.channel().attr(Constants.ORIGINAL_CHANNEL_TIMEOUT).set(null);
    }

    /**
     * Check if a given content is last httpContent.
     *
     * @param httpContent new content.
     * @return true or false.
     */
    public static boolean isLastHttpContent(HttpContent httpContent) {
        return httpContent instanceof LastHttpContent;
    }

    /**
     * Send back no entity body response and close the connection. This function is mostly used
     * when we send back error messages.
     *
     * @param ctx connection
     * @param status response status
     * @param httpVersion of the response
     * @param serverName server name
     */
    public static void sendAndCloseNoEntityBodyResp(ChannelHandlerContext ctx, HttpResponseStatus status,
                                                    HttpVersion httpVersion, String serverName) {
        HttpResponse outboundResponse = new DefaultHttpResponse(httpVersion, status);
        outboundResponse.headers().set(HttpHeaderNames.CONTENT_LENGTH, 0);
        outboundResponse.headers().set(HttpHeaderNames.CONNECTION.toString(), Constants.CONNECTION_CLOSE);
        outboundResponse.headers().set(HttpHeaderNames.SERVER.toString(), serverName);
        ChannelFuture outboundRespFuture = ctx.channel().writeAndFlush(outboundResponse);
        outboundRespFuture.addListener(
                (ChannelFutureListener) channelFuture -> LOG.warn("Failed to send {}", status.reasonPhrase()));
        ctx.channel().close();
    }

    /**
     * Checks for status of the response write operation.
     *
     * @param inboundRequestMsg        request message received from the client
     * @param outboundRespStatusFuture the future of outbound response write operation
     * @param channelFuture            the channel future related to response write operation
     */
    public static void checkForResponseWriteStatus(HttpCarbonMessage inboundRequestMsg,
                                           HttpResponseFuture outboundRespStatusFuture, ChannelFuture channelFuture) {
        channelFuture.addListener(writeOperationPromise -> {
            Throwable throwable = writeOperationPromise.cause();
            if (throwable != null) {
                if (throwable instanceof ClosedChannelException) {
                    throwable = new IOException(REMOTE_CLIENT_CLOSED_WHILE_WRITING_OUTBOUND_RESPONSE_HEADERS);
                }
                outboundRespStatusFuture.notifyHttpListener(throwable);
            } else {
                outboundRespStatusFuture.notifyHttpListener(inboundRequestMsg);
            }
        });
    }

    /**
     * Adds a listener to notify the outbound response future if an error occurs while writing the response message.
     *
     * @param outboundRespStatusFuture  the future of outbound response write operation
     * @param channelFuture             the channel future related to response write operation
     * @param http2OutboundRespListener the http/2 outbound response listener
     */
    public static void addResponseWriteFailureListener(HttpResponseFuture outboundRespStatusFuture,
                                                       ChannelFuture channelFuture,
                                                       Http2OutboundRespListener http2OutboundRespListener) {
        channelFuture.addListener(writeOperationPromise -> {
            Throwable throwable = writeOperationPromise.cause();
            if (throwable != null) {
                if (throwable instanceof ClosedChannelException) {
                    throwable = new IOException(REMOTE_CLIENT_CLOSED_WHILE_WRITING_OUTBOUND_RESPONSE_HEADERS);
                }

                if (http2OutboundRespListener.getOutboundResponseMsg() != null) {
                    http2OutboundRespListener.getOutboundResponseMsg().setIoException(
                            new IOException(REMOTE_CLIENT_CLOSED_WHILE_WRITING_OUTBOUND_RESPONSE_HEADERS));
                }

                if (LOG.isDebugEnabled()) {
                    LOG.debug("Remove response writer and backpressure listener in case of failure");
                }
                http2OutboundRespListener.removeBackPressureListener();
                http2OutboundRespListener.removeDefaultResponseWriter();
                outboundRespStatusFuture.notifyHttpListener(throwable);
            }
        });
    }

    /**
     * Creates HTTP carbon message.
     *
     * @param httpMessage HTTP message
     * @param ctx Channel handler context
     * @return HttpCarbonMessage
     */
    public static HttpCarbonMessage createHTTPCarbonMessage(HttpMessage httpMessage, ChannelHandlerContext ctx) {
        Listener contentListener = new DefaultListener(ctx);
        return new HttpCarbonMessage(httpMessage, contentListener);
    }

    /**
     * Adds the idle state handler directly after the HTTP codec, so that no handler holding reads back can hide a
     * message's progress from it.
     */
    public static void addIdleStateHandler(ChannelPipeline pipeline, String consumerName,
                                           IdleStateHandler idleStateHandler) {
        for (String codecName : HTTP_CODEC_HANDLER_NAMES) {
            if (pipeline.get(codecName) != null) {
                pipeline.addAfter(codecName, Constants.IDLE_STATE_HANDLER, idleStateHandler);
                return;
            }
        }
        if (pipeline.get(consumerName) == null) {
            pipeline.addLast(Constants.IDLE_STATE_HANDLER, idleStateHandler);
        } else {
            pipeline.addBefore(consumerName, Constants.IDLE_STATE_HANDLER, idleStateHandler);
        }
    }

    /**
     * Removes handlers from the pipeline if they are present.
     *
     * @param pipeline     the channel pipeline
     * @param handlerNames names of the handlers to be removed
     */
    public static void safelyRemoveHandlers(ChannelPipeline pipeline, String... handlerNames) {
        for (String name : handlerNames) {
            if (pipeline.get(name) != null) {
                pipeline.remove(name);
            } else {
                LOG.debug("Trying to remove not engaged {} handler from the pipeline", name);
            }
        }
    }

    /**
     * Create a HttpCarbonMessage using the netty inbound http request.
     * @param httpRequestHeaders of inbound request
     * @param ctx of the inbound request
     * @param sourceHandler instance which handled the particular request
     * @return HttpCarbon message
     */
    public static HttpCarbonMessage createInboundReqCarbonMsg(HttpRequest httpRequestHeaders,
            ChannelHandlerContext ctx, SourceHandler sourceHandler) {

        HttpCarbonMessage inboundRequestMsg =
                new HttpCarbonRequest(httpRequestHeaders, new DefaultListener(ctx));
        inboundRequestMsg.setProperty(Constants.POOLED_BYTE_BUFFER_FACTORY, new PooledDataStreamerFactory(ctx.alloc()));

        inboundRequestMsg.setProperty(Constants.CHNL_HNDLR_CTX, ctx);
        inboundRequestMsg.setProperty(Constants.SRC_HANDLER, sourceHandler);
        HttpVersion protocolVersion = httpRequestHeaders.protocolVersion();
        inboundRequestMsg.setHttpVersion(protocolVersion.majorVersion() + "." + protocolVersion.minorVersion());
        inboundRequestMsg.setHttpMethod(httpRequestHeaders.method().name());
        InetSocketAddress localAddress = null;

        //This check was added because in case of netty embedded channel, this could be of type 'EmbeddedSocketAddress'.
        if (ctx.channel().localAddress() instanceof InetSocketAddress) {
            localAddress = (InetSocketAddress) ctx.channel().localAddress();
        }
        inboundRequestMsg.setProperty(Constants.LISTENER_PORT, localAddress != null ? localAddress.getPort() : null);
        inboundRequestMsg.setProperty(Constants.LISTENER_INTERFACE_ID, sourceHandler.getInterfaceId());
        inboundRequestMsg.setProperty(Constants.PROTOCOL, Constants.HTTP_SCHEME);

        boolean isSecuredConnection = false;
        if (ctx.channel().pipeline().get(Constants.SSL_HANDLER) != null) {
            isSecuredConnection = true;
        }
        inboundRequestMsg.setProperty(Constants.IS_SECURED_CONNECTION, isSecuredConnection);

        inboundRequestMsg.setProperty(Constants.LOCAL_ADDRESS, ctx.channel().localAddress());
        inboundRequestMsg.setProperty(Constants.REMOTE_ADDRESS, sourceHandler.getRemoteAddress());
        inboundRequestMsg.setRequestUrl(httpRequestHeaders.uri());
        inboundRequestMsg.setProperty(Constants.TO, httpRequestHeaders.uri());
        inboundRequestMsg.setProperty(MUTUAL_SSL_HANDSHAKE_RESULT,
                ctx.channel().attr(Constants.MUTUAL_SSL_RESULT_ATTRIBUTE).get());
        inboundRequestMsg.setProperty(BASE_64_ENCODED_CERT,
                ctx.channel().attr(Constants.BASE_64_ENCODED_CERT_ATTRIBUTE).get());
        inboundRequestMsg.setProperty(OUTBOUND_ACCESS_LOG_MESSAGES, new ArrayList<>());

        return inboundRequestMsg;
    }

    /**
     * Create a HttpCarbonMessage using the netty inbound response message.
     * @param ctx of the inbound response message
     * @param httpResponseHeaders of the inbound response message
     * @param outboundRequestMsg is the correlated outbound request message
     * @param socketIdleTimeout the configured client timeout, which also bounds the response body reads
     * @return HttpCarbon message
     */
    public static HttpCarbonMessage createInboundRespCarbonMsg(ChannelHandlerContext ctx,
                                                               HttpResponse httpResponseHeaders,
                                                               HttpCarbonMessage outboundRequestMsg,
                                                               int socketIdleTimeout) {
        HttpCarbonMessage inboundResponseMsg = new HttpCarbonResponse(httpResponseHeaders,
                resolveEntityWaitTime(socketIdleTimeout), new DefaultListener(ctx));
        inboundResponseMsg.setProperty(Constants.POOLED_BYTE_BUFFER_FACTORY,
                new PooledDataStreamerFactory(ctx.alloc()));

        inboundResponseMsg.setProperty(Constants.DIRECTION, Constants.DIRECTION_RESPONSE);
        inboundResponseMsg.setHttpStatusCode(httpResponseHeaders.status().code());

        //copy required properties for service chaining from incoming carbon message to the response carbon message
        //copy shared worker pool
        inboundResponseMsg.setProperty(Constants.EXECUTOR_WORKER_POOL, outboundRequestMsg
                .getProperty(Constants.EXECUTOR_WORKER_POOL));

        return inboundResponseMsg;
    }

    /**
     * Resolves how long a blocking read on an inbound entity body may wait. It trails the configured client timeout
     * by {@link #ENTITY_WAIT_GRACE_MILLIS}, because the idle timeout handlers end a stalled body at that timeout
     * with the precise cause, and a read bound that expired first would replace it with a generic one. The bound
     * therefore only takes effect when no such report ever arrives. The endpoint default applies when no timeout
     * was configured.
     *
     * @param socketIdleTimeout the configured socket idle timeout in milliseconds
     * @return the wait time to use in milliseconds
     */
    public static int resolveEntityWaitTime(int socketIdleTimeout) {
        if (socketIdleTimeout <= 0) {
            return Constants.ENDPOINT_TIMEOUT;
        }
        return (int) Math.min((long) socketIdleTimeout + ENTITY_WAIT_GRACE_MILLIS, Integer.MAX_VALUE);
    }

    /**
     * Check whether a connection should alive or not.
     * @param keepAliveConfig of the connection
     * @param outboundRequestMsg of this particular transaction
     * @return true if the connection should be kept alive
     * @throws ConfigurationException for invalid configurations
     */
    public static boolean isKeepAlive(KeepAliveConfig keepAliveConfig, HttpCarbonMessage outboundRequestMsg,
                                      HttpCarbonMessage inboundRequestMsg) throws ConfigurationException {
        switch (keepAliveConfig) {
        case AUTO:
            if (Float.valueOf(outboundRequestMsg.getHttpVersion()) <= Constants.HTTP_1_0) {
                return false;
            }
            if (inboundRequestMsg.getHeaders().contains(HttpHeaderNames.CONNECTION)) {
                String connectionHeader = inboundRequestMsg.getHeaders().get(HttpHeaderNames.CONNECTION);
                return Objects.isNull(connectionHeader) ||
                        !connectionHeader.equalsIgnoreCase(HttpHeaderValues.CLOSE.toString());
            }
            return true;
        case ALWAYS:
            return true;
        case NEVER:
            return false;
        default:
            // The execution will never reach here. In case execution reach here means it should be an invalid value
            // for keep-alive configurations.
            throw new ConfigurationException("Invalid keep-alive configuration value : " + keepAliveConfig);
        }
    }

    /**
     * Check whether a particular request is expecting continue.
     * @param inboundRequestMsg in question
     * @return true if the request expects 100-continue response
     */
    public static boolean is100ContinueRequest(HttpCarbonMessage inboundRequestMsg) {
        return HEADER_VAL_100_CONTINUE.equalsIgnoreCase(
                inboundRequestMsg.getHeader(HttpHeaderNames.EXPECT.toString()));
    }

    /**
     * Decide whether the connection should be kept open.
     *
     * @param keepAliveConfig         Represents keepalive configuration
     * @param requestConnectionHeader Connection header of the request
     * @param httpVersion             Represents HTTP version
     * @return A boolean indicating whether to keep the connection open or not
     */
    public static boolean isKeepAliveConnection(KeepAliveConfig keepAliveConfig, String requestConnectionHeader,
                                                String httpVersion) {
        if (keepAliveConfig == null || keepAliveConfig == AUTO) {
            if (Float.valueOf(httpVersion) <= Constants.HTTP_1_0) {
                return requestConnectionHeader != null && requestConnectionHeader
                        .equalsIgnoreCase(Constants.CONNECTION_KEEP_ALIVE);
            } else {
                return requestConnectionHeader == null || !requestConnectionHeader
                        .equalsIgnoreCase(Constants.CONNECTION_CLOSE);
            }
        } else {
            return keepAliveConfig == ALWAYS;
        }
    }

    /**
     * Disable host name verification if it is set to false by the user.
     *
     * @param sslEngine ssl engine
     */
    public static void setHostNameVerfication(SSLEngine sslEngine) {
        SSLParameters sslParams = sslEngine.getSSLParameters();
        sslParams.setEndpointIdentificationAlgorithm(Constants.HTTPS_SCHEME);
        sslEngine.setSSLParameters(sslParams);
    }

    /**
     * Use this method to get the {@link BackPressureHandler} in the pipeline. This requires a {@link
     * ChannelHandlerContext} of a handler in the pipeline.
     *
     * @param channelContext the channelContext which will be used to obtain the {@link BackPressureHandler} in the
     *                       pipeline.
     * @return The {@link BackPressureHandler} in the pipeline.
     */
    public static BackPressureHandler getBackPressureHandler(ChannelHandlerContext channelContext) {
        return (BackPressureHandler) channelContext.pipeline().get(Constants.BACK_PRESSURE_HANDLER);

    }

    /**
     * Sets the backPressure listener the to the Observable of the handler.
     *
     * @param outboundMessage     represents the outbound request or response
     * @param backpressureHandler the handler that checks the writability
     * @param ctx                 represents channel handler context
     */
    public static void setBackPressureListener(HttpCarbonMessage outboundMessage,
                                               BackPressureHandler backpressureHandler, ChannelHandlerContext ctx) {
        if (backpressureHandler != null) {
            if (outboundMessage.isPassthrough()) {
                setPassthroughBackOffListener(outboundMessage, backpressureHandler, ctx);
            } else {
                backpressureHandler.getBackPressureObservable().setListener(
                    new DefaultBackPressureListener());
            }
        }
    }

    /**
     * Based on the inbound listener type, sets the relevant backpressure listener. Passthrough scenarios
     * that are applicable here are (request HTTP/1.1-HTTP/1.1), (request HTTP/2-HTTP/1.1), (response HTTP/1.1-HTTP/1.1)
     * and (response HTTP/2-HTTP/1.1).
     *
     * @param outboundMessage     represent the outbound request or response
     * @param backpressureHandler the handler that checks the writability
     * @param ctx                 represents channel handler context
     */
    private static void setPassthroughBackOffListener(HttpCarbonMessage outboundMessage,
                                                      BackPressureHandler backpressureHandler,
                                                      ChannelHandlerContext ctx) {
        Listener inboundListener = outboundMessage.getListener();
        if (inboundListener instanceof Http2InboundContentListener) {
            backpressureHandler.getBackPressureObservable().setListener(
                new Http2PassthroughBackPressureListener((Http2InboundContentListener) inboundListener));
        } else if (inboundListener instanceof DefaultListener && ctx != null) {
            backpressureHandler.getBackPressureObservable().setListener(
                new PassthroughBackPressureListener(ctx, (DefaultListener) inboundListener));
        }
    }

    /**
     * Checks if channel is unWritable and notifies BackPressure observable.
     *
     * @param context             The context on which to check writablity.
     * @param backpressureHandler The back pressure handler with the observable.
     */
    public static void checkUnWritabilityAndNotify(ChannelHandlerContext context,
                                                   BackPressureHandler backpressureHandler) {
        if (backpressureHandler != null) {
            Channel channel = context.channel();
            backpressureHandler.getBackPressureObservable().notifyUnWritableIfStreamUnwritable(
                    () -> channel.isWritable() || !channel.isActive());
        }
    }

    /**
     * Applies the per-connection settings of the SSL config (handshake timeout, session reuse and named groups) to
     * the SSL handler before the handshake starts.
     *
     * @param sslConfig  the SSL config
     * @param sslHandler the SSL handler of the connection
     */
    public static void configureSslHandler(SSLConfig sslConfig, SslHandler sslHandler) {
        applyNamedGroups(sslConfig, sslHandler.engine());
        long handshakeTimeout = sslConfig.getHandshakeTimeOut();
        if (handshakeTimeout > 0) {
            sslHandler.setHandshakeTimeout(handshakeTimeout, TimeUnit.SECONDS);
        }
        if (!sslConfig.isShareSession()) {
            // shareSession=false: invalidate the session after the handshake (best-effort, tickets can still resume).
            sslHandler.handshakeFuture().addListener(future -> {
                if (future.isSuccess()) {
                    sslHandler.engine().getSession().invalidate();
                }
            });
        }
    }

    private static final AtomicBoolean NAMED_GROUPS_FAILURE_LOGGED = new AtomicBoolean();

    private static void applyNamedGroups(SSLConfig sslConfig, SSLEngine engine) {
        String[] namedGroups = sslConfig.getNamedGroups();
        if (namedGroups == null || namedGroups.length == 0 || engine instanceof ReferenceCountedOpenSslEngine) {
            return;
        }
        try {
            SSLParameters parameters = engine.getSSLParameters();
            parameters.setNamedGroups(namedGroups);
            engine.setSSLParameters(parameters);
        } catch (RuntimeException e) {
            if (NAMED_GROUPS_FAILURE_LOGGED.compareAndSet(false, true)) {
                LOG.warn("Could not set the TLS named groups {}: {}", String.join(",", namedGroups), e.getMessage());
            } else {
                LOG.debug("Could not set the TLS named groups: {}", e.getMessage());
            }
        }
    }

    public static long ticksInNanos() {
        return System.nanoTime();
    }

    // The current time according to the ticker of the event loop the channel is registered to. That is the clock
    // Netty's own timeout handlers (e.g. IdleStateHandler) use, so code reasoning alongside them stays on the same
    // time base, and a test can drive both with a mock ticker. Falls back to Netty's system ticker, whose origin
    // differs from that of System.nanoTime(), for a channel that is not registered to an event loop yet.
    public static long ticksInNanos(Channel channel) {
        return channel.isRegistered() ? channel.eventLoop().ticker().nanoTime() : Ticker.systemTicker().nanoTime();
    }

    public static ScheduledFuture<?> schedule(ChannelHandlerContext ctx, Runnable task, long delay) {
        return ctx.executor().schedule(task, delay, TimeUnit.NANOSECONDS);
    }

    public static void setCorrelationIdForLogging(ChannelPipeline pipeline, ChannelInboundHandlerAdapter srcHandler) {
        if (srcHandler != null && pipeline.get(Constants.HTTP_TRACE_LOG_HANDLER) != null) {
            HttpTraceLoggingHandler loggingHandler = (HttpTraceLoggingHandler)
                    pipeline.get(Constants.HTTP_TRACE_LOG_HANDLER);
            if (srcHandler instanceof SourceHandler) {
                SourceHandler h1SourceHandler = (SourceHandler) srcHandler;
                loggingHandler.setCorrelatedSourceId(
                        h1SourceHandler.getInboundChannelContext().channel().id().asShortText());
            } else if (srcHandler instanceof Http2SourceHandler) {
                Http2SourceHandler h2SourceHandler = (Http2SourceHandler) srcHandler;
                loggingHandler.setCorrelatedSourceId(
                        h2SourceHandler.getInboundChannelContext().channel().id().asShortText());
            }
        }
    }

    public static void handleOutboundConnectionHeader(SenderConfiguration senderConfiguration,
                                                HttpCarbonMessage httpOutboundRequest) {
        switch (senderConfiguration.getKeepAliveConfig()) {
            case AUTO:
                if (Float.valueOf(senderConfiguration.getHttpVersion()) >= Constants.HTTP_1_1) {
                    httpOutboundRequest
                            .setHeader(HttpHeaderNames.CONNECTION.toString(), Constants.CONNECTION_KEEP_ALIVE);
                } else {
                    httpOutboundRequest.setHeader(HttpHeaderNames.CONNECTION.toString(), Constants.CONNECTION_CLOSE);
                }
                break;
            case ALWAYS:
                httpOutboundRequest.setHeader(HttpHeaderNames.CONNECTION.toString(), Constants.CONNECTION_KEEP_ALIVE);
                break;
            case NEVER:
                httpOutboundRequest.setHeader(HttpHeaderNames.CONNECTION.toString(), Constants.CONNECTION_CLOSE);
                break;
            default:
                //Do nothing
                break;
        }
        // Add proxy-authorization header if proxy is enabled and scheme is http
        ProxyServerConfiguration proxyConfig = senderConfiguration.getProxyServerConfiguration();
        if (senderConfiguration.getScheme().equals(HTTP_SCHEME) &&
                proxyConfig != null && proxyConfig.getProxyUsername() != null &&
                proxyConfig.getProxyPassword() != null) {
            setProxyAuthorizationHeader(proxyConfig, httpOutboundRequest);
        }
    }

    private static void setProxyAuthorizationHeader(ProxyServerConfiguration proxyConfig,
                                                    HttpCarbonMessage httpOutboundRequest) {
        ByteBuf authz = Unpooled.copiedBuffer(
                proxyConfig.getProxyUsername() + COLON + proxyConfig.getProxyPassword(), CharsetUtil.UTF_8);
        ByteBuf authzBase64 = Base64.encode(authz, false);
        CharSequence authorization = new AsciiString("Basic " + authzBase64.toString(CharsetUtil.US_ASCII));
        httpOutboundRequest.setHeader(HttpHeaderNames.PROXY_AUTHORIZATION.toString(), authorization);
        authz.release();
        authzBase64.release();
    }

    public static void setForwardedExtension(ForwardedExtensionConfig forwardedConfig,
                                             String localAddress, HttpCarbonMessage httpOutboundRequest) {
        if (forwardedConfig == ForwardedExtensionConfig.DISABLE) {
            return;
        }

        ForwardedHeaderUpdater headerUpdater = new ForwardedHeaderUpdater(httpOutboundRequest, localAddress);
        if (headerUpdater.isForwardedHeaderRequired()) {
            headerUpdater.setForwardedHeader();
            return;
        }
        if (headerUpdater.isXForwardedHeaderRequired()) {
            if (forwardedConfig == ForwardedExtensionConfig.ENABLE) {
                headerUpdater.setDefactoForwardedHeaders();
                return;
            }
            headerUpdater.transformAndSetForwardedHeader();
            return;
        }
        LOG.warn("Both Forwarded and X-Forwarded-- headers are present. Hence updating only the forwarded header");
        headerUpdater.setForwardedHeader();
    }

    public static void setMutualSslStatus(ChannelHandlerContext ctx, SSLEngine sslEngine) {
        if (sslEngine.getWantClientAuth() || sslEngine.getNeedClientAuth()) {
            try {
                // When retrieving certificates, if the client hasn't provided any certificates, it will throw the
                // SSLPeerUnverifiedException exception. That means mutual ssl has failed. Only 1-way ssl has
                // succeeded.
                Certificate[] certs = sslEngine.getSession().getPeerCertificates();
                X509Certificate endUserCert = (X509Certificate) certs[0];
                endUserCert.checkValidity(new Date());
                String base64EncodedCert = java.util.Base64.getEncoder().encodeToString(endUserCert.getEncoded());
                ctx.channel().attr(Constants.MUTUAL_SSL_RESULT_ATTRIBUTE).set(MUTUAL_SSL_PASSED);
                ctx.channel().attr(Constants.BASE_64_ENCODED_CERT_ATTRIBUTE).set(base64EncodedCert);
            } catch (SSLPeerUnverifiedException | CertificateExpiredException | CertificateNotYetValidException
                        | CertificateEncodingException e) {
                ctx.channel().attr(Constants.MUTUAL_SSL_RESULT_ATTRIBUTE).set(MUTUAL_SSL_FAILED);
            }
        } else {
            ctx.channel().attr(Constants.MUTUAL_SSL_RESULT_ATTRIBUTE).set(MUTUAL_SSL_DISABLED);
        }
    }

    public static void setAlpnProtocols(SSLEngine sslEngine) {
        SSLParameters sslParams = sslEngine.getSSLParameters();
        String[] protocols = {HTTP_1_1};
        sslParams.setApplicationProtocols(protocols);
        sslEngine.setSSLParameters(sslParams);
    }

    /**
     * The connection-level receive window for a stream window and the number of streams that can be open at once: the
     * sum of all stream windows, so a stream whose data is not consumed can never hold back another stream through
     * the connection window. It is capped at the largest window HTTP/2 allows. A non-positive stream count, which
     * allows no streams, falls back to the stream window.
     *
     * @param streamWindowSize the initial receive window of each stream
     * @param maxActiveStreams the number of streams that can be open on the connection at once
     * @return the receive window to give the whole connection
     */
    public static int connectionWindowSize(int streamWindowSize, int maxActiveStreams) {
        if (maxActiveStreams <= 0) {
            return streamWindowSize;
        }
        return (int) Math.min((long) streamWindowSize * maxActiveStreams, Http2CodecUtil.MAX_INITIAL_WINDOW_SIZE);
    }

    /**
     * Raises the connection-level receive window to the given size. SETTINGS_INITIAL_WINDOW_SIZE only applies to
     * streams, and the connection window stays at 65,535 bytes until it is raised with a WINDOW_UPDATE on stream 0,
     * which must not be sent before the connection preface. Must run on the channel's event loop.
     * <p>
     * The connection is always refilled to the new size. Netty sends the WINDOW_UPDATE straight away only when the
     * current window is at most half of it, so for a size below about 128 KB the window grows once that much has
     * been received.
     *
     * @param connection the HTTP/2 connection
     * @param windowSize the receive window to give the whole connection
     * @return true if a WINDOW_UPDATE was written and needs to be flushed
     * @throws Http2Exception if the window cannot be updated
     */
    public static boolean expandConnectionWindow(Http2Connection connection, int windowSize) throws Http2Exception {
        Http2Stream connectionStream = connection.connectionStream();
        Http2LocalFlowController localFlowController = connection.local().flowController();
        int delta = windowSize - localFlowController.initialWindowSize(connectionStream);
        if (delta <= 0) {
            return false;
        }
        int windowBefore = localFlowController.windowSize(connectionStream);
        localFlowController.incrementWindowSize(connectionStream, delta);
        return localFlowController.windowSize(connectionStream) != windowBefore;
    }

    // True if the stream is quiet because of HTTP/2 flow control - our inbound window closed on an unconsumed
    // message, or our outbound message queued waiting on the peer's window - rather than an unresponsive peer.
    public static boolean isStreamBlockedByFlowControl(Http2Connection connection, int streamId) {
        if (connection == null) {
            return false;
        }
        Http2Stream stream = connection.stream(streamId);
        if (stream == null) {
            return false;
        }
        try {
            Http2LocalFlowController localFlowController = connection.local().flowController();
            // The peer cannot send: we have not consumed what it already delivered.
            if (localFlowController.windowSize(stream) <= 0) {
                return true;
            }
            // The shared connection window is exhausted by unconsumed content on this or a sibling stream.
            if (localFlowController.unconsumedBytes(stream) > 0
                    && localFlowController.windowSize(connection.connectionStream()) <= 0) {
                return true;
            }
            // We cannot send: our message is queued because the peer has not opened its window.
            return connection.remote().flowController().hasFlowControlled(stream);
        } catch (RuntimeException e) {
            LOG.debug("Could not read the flow control state of stream {}", streamId, e);
            return false;
        }
    }

    // Sets the maxBackPressureStallTime allowance, in seconds. Called once during module initialisation.
    public static void setMaxBackPressureStallTime(double seconds) {
        maxBackPressureStallTimeNanos = seconds < 0 ? -1L : (long) (seconds * 1_000_000_000L);
    }

    // True if a back-pressure stall that began at stallStartTimeNanos (from ticksInNanos()) is still within
    // its maxBackPressureStallTime allowance.
    public static boolean isWithinBackPressureStallLimit(long stallStartTimeNanos) {
        return isWithinBackPressureStallLimit(stallStartTimeNanos, ticksInNanos());
    }

    // Same as above, with the current time, on the same time base as stallStartTimeNanos, given by the caller.
    public static boolean isWithinBackPressureStallLimit(long stallStartTimeNanos, long nowNanos) {
        long limitNanos = maxBackPressureStallTimeNanos;
        if (limitNanos < 0) {
            return true;
        }
        if (limitNanos == 0) {
            return false;
        }
        return nowNanos - stallStartTimeNanos < limitNanos;
    }

    // Remaining maxBackPressureStallTime allowance in nanoseconds for a stall that began at stallStartTimeNanos,
    // or negative if the allowance is unlimited. Lets a caller reschedule its own recheck for exactly when the
    // allowance runs out instead of waiting for the next fixed idle period.
    public static long remainingBackPressureStallNanos(long stallStartTimeNanos) {
        return remainingBackPressureStallNanos(stallStartTimeNanos, ticksInNanos());
    }

    // Same as above, with the current time, on the same time base as stallStartTimeNanos, given by the caller.
    public static long remainingBackPressureStallNanos(long stallStartTimeNanos, long nowNanos) {
        long limitNanos = maxBackPressureStallTimeNanos;
        if (limitNanos < 0) {
            return -1L;
        }
        return Math.max(0L, limitNanos - (nowNanos - stallStartTimeNanos));
    }
}
