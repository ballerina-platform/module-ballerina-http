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

import io.ballerina.compiler.syntax.tree.ClientResourceAccessActionNode;
import io.ballerina.compiler.syntax.tree.ComputedResourceAccessSegmentNode;
import io.ballerina.compiler.syntax.tree.ExpressionNode;
import io.ballerina.compiler.syntax.tree.Node;
import io.ballerina.compiler.syntax.tree.SeparatedNodeList;
import io.ballerina.stdlib.http.compiler.staticcodeanalyzer.HttpResourceRuleContext;
import io.ballerina.stdlib.http.compiler.staticcodeanalyzer.ScanToolCompatibility;

import java.util.List;

import static io.ballerina.stdlib.http.compiler.staticcodeanalyzer.HttpStaticAnalysisUtils.getUsedParamNames;
import static io.ballerina.stdlib.http.compiler.staticcodeanalyzer.HttpRule.AVOID_TRAVERSING_ATTACKS;

/**
 * Rule to avoid traversing attacks in HTTP services where the resource level raw parameters are used in the
 * client request path.
 *
 * @since 2.15.0
 */
public class AvoidTraversingAttacksRule implements HttpResourceRule {
    private static final String MESSAGE =
            "The request path segment `%s` is derived from user input.";
    private static final String HINT =
            "Validate `%s` against an allow-list of permitted values before using it in the request.";

    @Override
    public void analyze(HttpResourceRuleContext context) {
        // Considering only resource method type invocations. For remote method invocations, the entire URL is an
        // argument, so skipping that analysis.
        List<ClientResourceAccessActionNode> clientResourceActionNodes = context.functionBodyExpressions().stream()
                .filter(exprNodeInfo -> exprNodeInfo.expression() instanceof ClientResourceAccessActionNode)
                .map(exprNodeInfo -> (ClientResourceAccessActionNode) exprNodeInfo.expression())
                .toList();

        for (ClientResourceAccessActionNode clientResourceActionNode : clientResourceActionNodes) {
            analyzeClientResourceAccess(clientResourceActionNode, context);
        }
    }

    @Override
    public int getRuleId() {
        return AVOID_TRAVERSING_ATTACKS.getId();
    }

    @Override
    public boolean isApplicable(HttpResourceRuleContext context) {
        return !context.resourceParamNames().isEmpty() && !context.functionBodyExpressions().isEmpty();
    }

    private void analyzeClientResourceAccess(ClientResourceAccessActionNode clientResourceActionNode,
                                           HttpResourceRuleContext context) {
        SeparatedNodeList<Node> resourceAccessPaths = clientResourceActionNode.resourceAccessPath();

        for (Node resourceAccessPath : resourceAccessPaths) {
            if (!(resourceAccessPath instanceof ComputedResourceAccessSegmentNode computedResourceAccessSegment)) {
                continue;
            }
            ExpressionNode expression = computedResourceAccessSegment.expression();
            if (getUsedParamNames(expression).stream().anyMatch(context.resourceParamNames()::contains)) {
                String code = ScanToolCompatibility.code(expression);
                ScanToolCompatibility.reportIssue(context.reporter(), context.document(),
                        computedResourceAccessSegment.location(), getRuleId(), MESSAGE, code, HINT, code);
            }
        }
    }
}
