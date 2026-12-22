/*
 * Copyright (c) 2016, WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
 *
 * WSO2 Inc. licenses this file to you under the Apache License,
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

package io.ballerina.stdlib.http.api;

import io.ballerina.runtime.api.Runtime;
import io.ballerina.runtime.api.concurrent.StrandMetadata;
import io.ballerina.runtime.api.creators.ValueCreator;
import io.ballerina.runtime.api.values.BError;
import io.ballerina.stdlib.http.api.nativeimpl.ModuleUtils;
import io.ballerina.stdlib.http.api.nativeimpl.pipelining.PipeliningHandler;
import io.ballerina.stdlib.http.transport.message.HttpCarbonMessage;
import io.ballerina.stdlib.http.uri.DispatcherUtil;
import io.ballerina.stdlib.http.uri.URITemplateException;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.HttpHeaderNames;

import java.util.HashMap;
import java.util.Map;

import static io.ballerina.stdlib.http.api.HttpErrorType.INTERNAL_RESOURCE_DISPATCHING_SERVER_ERROR;
import static io.ballerina.stdlib.http.api.HttpErrorType.INTERNAL_RESOURCE_NOT_FOUND_ERROR;

/**
 * Resource level dispatchers handler for HTTP protocol.
 */
public class ResourceDispatcher {

    public static Resource findResource(Service service, HttpCarbonMessage inboundRequest) {
        return findResource(service, inboundRequest, null);
    }

    public static Resource findResource(Service service, HttpCarbonMessage inboundRequest, Runtime runtime) {
        String method = inboundRequest.getHttpMethod();
        String subPath = (String) inboundRequest.getProperty(HttpConstants.SUB_PATH);
        subPath = sanitizeSubPath(subPath);
        HttpResourceArguments resourceArgumentValues = new HttpResourceArguments();
        try {
            Resource resource = service.getUriTemplate().matches(subPath, resourceArgumentValues, inboundRequest);
            if (resource instanceof HttpIntrospectionResource introspectionResource) {
                handleOasResourceRequest(inboundRequest, introspectionResource, service, runtime);
                return null;
            }
            if (resource instanceof HttpSwaggerUiResource swaggerUiResource) {
                handleOasResourceRequest(inboundRequest, swaggerUiResource, service, runtime);
                return null;
            }
            if (resource != null) {
                inboundRequest.setProperty(HttpConstants.RESOURCE_ARGS, resourceArgumentValues);
                inboundRequest.setProperty(HttpConstants.RESOURCES_CORS, resource.getCorsHeaders());
                return resource;
            } else {
                if (method.equals(HttpConstants.HTTP_METHOD_OPTIONS)) {
                    handleOptionsRequest(inboundRequest, service);
                } else {
                    String message = "no matching resource found for path : " +
                            inboundRequest.getProperty(HttpConstants.TO) + " , method : " + method;
                    throw HttpUtil.createHttpStatusCodeError(INTERNAL_RESOURCE_NOT_FOUND_ERROR, message);
                }
                return null;
            }
        } catch (URITemplateException e) {
            throw HttpUtil.createHttpStatusCodeError(INTERNAL_RESOURCE_DISPATCHING_SERVER_ERROR, e.getMessage());
        }
    }

    private static String sanitizeSubPath(String subPath) {
        if ("/".equals(subPath)) {
            return subPath;
        }
        if (!subPath.startsWith("/")) {
            subPath = HttpConstants.DEFAULT_BASE_PATH + subPath;
        }
        subPath = subPath.endsWith("/") ? subPath.substring(0, subPath.length() - 1) : subPath;
        return subPath;
    }

    private static void handleOptionsRequest(HttpCarbonMessage cMsg, Service service) {
        HttpCarbonMessage response = HttpUtil.createHttpCarbonMessage(false);
        Object allowValue = cMsg.getProperty(HttpConstants.OPTIONS_ALLOW_VALUE);
        if (allowValue != null) {
            response.setHeader(HttpHeaderNames.ALLOW.toString(), allowValue.toString());
        } else if (HttpConstants.DEFAULT_BASE_PATH.equals(cMsg.getProperty(HttpConstants.SUB_PATH))
                && !service.getAllAllowedMethods().isEmpty()) {
            response.setHeader(HttpHeaderNames.ALLOW.toString(),
                               DispatcherUtil.concatValues(service.getAllAllowedMethods(), false));
        } else {
            String message = "no matching resource found for path : " + cMsg.getProperty(HttpConstants.TO)
                    + " , method : OPTIONS";
            throw HttpUtil.createHttpStatusCodeError(INTERNAL_RESOURCE_NOT_FOUND_ERROR, message);
        }
        CorsHeaderGenerator.process(cMsg, response, false);
        String introspectionResourcePathHeaderValue = service.getOasResourceLink();
        if (introspectionResourcePathHeaderValue != null) {
            response.setHeader(HttpConstants.LINK_HEADER, introspectionResourcePathHeaderValue);
        }
        response.setHttpStatusCode(204);
        response.addHttpContent(new DefaultLastHttpContent());
        PipeliningHandler.sendPipelinedResponse(cMsg, response);
        cMsg.waitAndReleaseAllEntities();
    }

    private static void handleOasResourceRequest(HttpCarbonMessage cMsg, HttpOASResource resource, Service service,
                                                 Runtime runtime) {
        if (!(service instanceof HttpService httpService) || !httpService.isServiceAuthEnabled()) {
            sendOasResource(cMsg, resource);
            return;
        }
        if (runtime == null) {
            throw HttpUtil.createHttpStatusCodeError(INTERNAL_RESOURCE_DISPATCHING_SERVER_ERROR,
                    "unable to authenticate the request to the OpenAPI resource");
        }
        // The auth handlers can make remote calls (LDAP, OAuth2 introspection), so they run off the I/O thread
        Thread.startVirtualThread(() -> {
            try {
                StrandMetadata metadata = new StrandMetadata(true,
                        new HashMap<>(Map.of(HttpConstants.INBOUND_MESSAGE, cMsg)));
                runtime.callMethod(ValueCreator.createObjectValue(ModuleUtils.getHttpPackage(),
                                HttpConstants.OAS_RESOURCE_AUTHENTICATOR_CLASS_NAME),
                        HttpConstants.OAS_RESOURCE_AUTHENTICATE_METHOD_NAME, metadata, httpService.getBalService());
            } catch (BError error) {
                new HttpCallableUnitCallback(cMsg, runtime).invokeErrorInterceptors(error, true);
                return;
            } catch (Throwable throwable) {
                new HttpCallableUnitCallback(cMsg, runtime).invokeErrorInterceptors(
                        HttpUtil.createHttpError(throwable), true);
                return;
            }
            sendOasResource(cMsg, resource);
        });
    }

    private static void sendOasResource(HttpCarbonMessage cMsg, HttpOASResource resource) {
        HttpCarbonMessage response = HttpUtil.createHttpCarbonMessage(false);
        response.waitAndReleaseAllEntities();
        response.addHttpContent(new DefaultLastHttpContent(Unpooled.wrappedBuffer(resource.getPayload())));
        response.setHeader(HttpHeaderNames.CONTENT_TYPE.toString(), resource.getContentType());
        response.setHttpStatusCode(200);
        PipeliningHandler.sendPipelinedResponse(cMsg, response);
        cMsg.waitAndReleaseAllEntities();
    }

    private ResourceDispatcher() {
    }
}
