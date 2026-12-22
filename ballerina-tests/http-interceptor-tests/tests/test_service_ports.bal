// Copyright (c) 2020 WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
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
// KIND, either express or implied. See the License for the
// specific language governing permissions and limitations
// under the License.

const int interceptorBasicTestsPort1 = 9615;
const int interceptorBasicTestsPort2 = 9616;
const int interceptorBasicTestsPort3 = 9617;
const int interceptorReturnsStatusTestPort = 9619;
const int interceptorExecutionOrderTestPort = 9620;
const int interceptorPassthroughTestPort = 9632;
const int interceptorBackendTestPort = 9633;
const int interceptorUserAgentTestPort = 9634;
const int getRequestInterceptorBasePathTestPort = 9588;
const int jwtInformationInReqCtxtTestPort = 9527;

const int requestInterceptorCallerRespondErrorTestPort = 9623;
const int requestInterceptorCtxNextTestPort = 9612;
const int requestInterceptorWithCallerRespondTestPort = 9583;
const int requestInterceptorDataBindingTestPort1 = 9584;
const int requestInterceptorDataBindingTestPort2 = 9585;
const int requestInterceptorWithoutCtxNextTestPort = 9586;
const int requestInterceptorBasePathTestPort = 9587;
const int requestInterceptorSkipTestPort = 9589;
const int requestInterceptorNegativeTestPort1 = 9590;
const int requestInterceptorNegativeTestPort2 = 9591;
const int requestInterceptorNegativeTestPort3 = 9592;
const int requestInterceptorNegativeTestPort4 = 9593;
const int requestInterceptorNegativeTestPort5 = 9594;
const int requestInterceptorNegativeTestPort6 = 9595;
const int requestInterceptorCallerRespondContinueTestPort = 9596;
const int requestInterceptorStringPayloadBindingTestPort = 9597;
const int requestInterceptorRecordPayloadBindingTestPort = 9598;
const int requestInterceptorRecordArrayPayloadBindingTestPort = 9599;
const int requestInterceptorByteArrayPayloadBindingTestPort = 9600;
const int requestInterceptorWithQueryParamTestPort = 9601;
const int requestInterceptorServiceConfigTestPort1 = 9602;
const int requestInterceptorServiceConfigTestPort2 = 9603;
const int interceptorReqInRespPathTestPort = 9604;

const int responseInterceptorNegativeTestPort1 = 9621;
const int responseInterceptorCallerRespondErrorTestPort = 9622;
const int responseInterceptorReturnsErrorTestPort = 9618;
const int responseInterceptorWithCallerRespondTestPort = 9608;
const int responseInterceptorCallerRespondContinueTestPort = 9609;
const int responseInterceptorWithoutCtxNextTestPort = 9610;
const int responseInterceptorSkipTestPort = 9611;

const int serviceErrorHandlingTestPort = 9613;
const int authErrorHandlingTestPort = 9626;
const int noServiceRegisteredTestPort = 9614;
const int singleServiceRegisteredTestPort = 9624;
const int multipleServiceRegisteredTestPort = 9625;
const int rootServiceRegisteredTestPort = 9627;
const int singleServiceWithListenerInterceptorsTestPort = 9628;
const int preReadPayloadBindingTestPort = 9680;
const int preReadLaxPayloadBindingTestPort = 9681;
const int preReadJsonPayloadBindingTestPort = 9682;
const int preReadXmlPayloadBindingTestPort = 9683;
const int preReadBinaryPayloadBindingTestPort = 9684;
const int bodyReleaseTestPort = 9656;
