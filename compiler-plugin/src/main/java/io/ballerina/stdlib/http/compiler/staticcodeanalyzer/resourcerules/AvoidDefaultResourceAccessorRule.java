/*
 * Copyright (c) 2025, WSO2 LLC. (http://www.wso2.com).
 *
 * WSO2 LLC. licenses this file to you under the Apache License,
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

package io.ballerina.stdlib.http.compiler.staticcodeanalyzer.resourcerules;

import io.ballerina.stdlib.http.compiler.staticcodeanalyzer.HttpResourceRuleContext;
import io.ballerina.stdlib.http.compiler.staticcodeanalyzer.ScanToolCompatibility;
import io.ballerina.tools.diagnostics.Location;

import java.util.Optional;

import static io.ballerina.stdlib.http.compiler.Constants.DEFAULT;
import static io.ballerina.stdlib.http.compiler.staticcodeanalyzer.HttpRule.AVOID_DEFAULT_RESOURCE_ACCESSOR;
import static io.ballerina.stdlib.http.compiler.staticcodeanalyzer.HttpStaticAnalysisUtils.unescapeIdentifier;

/**
 * Rule to avoid using 'default' as the resource accessor method name in HTTP services.
 *
 * @since 2.13.0
 */
public class AvoidDefaultResourceAccessorRule implements HttpResourceRule {
    private static final String MESSAGE =
            "The `%s` accessor makes the resource respond to every HTTP method.";
    private static final String HINT =
            "Replace `%s` with the HTTP methods the resource is meant to support.";

    @Override
    public void analyze(HttpResourceRuleContext context) {
        Optional<String> resourceMethodOptional = context.resourceMethodSymbol().getName();

        if (resourceMethodOptional.isPresent() &&
                DEFAULT.equalsIgnoreCase(unescapeIdentifier(resourceMethodOptional.get()))) {
            Location accessorLocation = context.resourceFunction().functionName().location();
            String accessor = ScanToolCompatibility.code(context.resourceFunction().functionName());
            ScanToolCompatibility.reportIssue(context.reporter(), context.document(), accessorLocation, getRuleId(),
                    MESSAGE, accessor, HINT, accessor);
        }
    }

    @Override
    public int getRuleId() {
        return AVOID_DEFAULT_RESOURCE_ACCESSOR.getId();
    }
}
