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

package io.ballerina.stdlib.http.compiler.staticcodeanalyzer;

import io.ballerina.compiler.syntax.tree.ExpressionNode;
import io.ballerina.compiler.syntax.tree.MappingConstructorExpressionNode;
import io.ballerina.compiler.syntax.tree.MappingFieldNode;
import io.ballerina.compiler.syntax.tree.Node;
import io.ballerina.compiler.syntax.tree.SpecificFieldNode;
import io.ballerina.compiler.syntax.tree.SyntaxKind;
import io.ballerina.projects.Document;
import io.ballerina.scan.Reporter;
import io.ballerina.tools.diagnostics.Location;

import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;

import static io.ballerina.stdlib.http.compiler.staticcodeanalyzer.HttpRule.AVOID_DISABLED_AUTH_PROVIDER_TLS;
import static io.ballerina.stdlib.http.compiler.staticcodeanalyzer.HttpRule.ENSURE_AUTHORIZATION_SCOPES;
import static io.ballerina.stdlib.http.compiler.staticcodeanalyzer.HttpRule.ENSURE_JWT_VERIFICATION;
import static io.ballerina.stdlib.http.compiler.staticcodeanalyzer.HttpStaticAnalysisUtils.findSpecificField;
import static io.ballerina.stdlib.http.compiler.staticcodeanalyzer.HttpStaticAnalysisUtils.getBooleanLiteralValue;
import static io.ballerina.stdlib.http.compiler.staticcodeanalyzer.HttpStaticAnalysisUtils.getEffectiveExpression;
import static io.ballerina.stdlib.http.compiler.staticcodeanalyzer.HttpStaticAnalysisUtils.getNestedMapping;
import static io.ballerina.stdlib.http.compiler.staticcodeanalyzer.HttpStaticAnalysisUtils.hasUnresolvableFields;

/**
 * Checks that apply to an authentication configuration record, wherever it appears.
 * <p>
 * The same configuration shapes are reachable from several unrelated places: a client passes them to its
 * constructor, a service declares them in {@code @http:ServiceConfig}, and an auth handler takes them at
 * construction. The checks live here so every entry point shares one implementation rather than diverging.
 * <p>
 * Each check that reports an absent field skips a record built with spread or computed fields, since those may well
 * supply the field.
 *
 * @since 2.17.6
 */
public final class AuthConfigAnalyzer {
    private static final String DISABLED_TLS_MESSAGE =
            "`%s` disables TLS certificate validation on the authentication provider client.";
    private static final String DISABLED_TLS_HINT =
            "Remove `%s` from the secure socket of the authentication provider client.";
    private static final String SCOPES_MESSAGE =
            "The listener authentication configuration sets no `%s`, so every authenticated caller is "
                    + "authorized.";
    private static final String SCOPES_HINT =
            "Set the `%s` that a caller needs, at the service or the resource.";
    private static final String JWT_MESSAGE = "The JWT validator does not set %s, so it skips %s.";
    private static final String JWT_HINT = "Set %s in the JWT validator configuration.";

    private static final String SECURE_SOCKET = "secureSocket";
    private static final String DISABLE = "disable";
    private static final String SCOPES = "scopes";
    private static final String SIGNATURE_CONFIG = "signatureConfig";
    private static final String ISSUER = "issuer";
    private static final String AUDIENCE = "audience";
    private static final String JWT_VALIDATOR_CONFIG = "jwtValidatorConfig";

    /**
     * The deepest nesting at which a secure socket appears inside an authentication configuration. A JWT validator
     * reaches its own at {@code signatureConfig.jwksConfig.clientConfig.secureSocket}.
     */
    private static final int MAX_SECURE_SOCKET_DEPTH = 4;

    private AuthConfigAnalyzer() {
    }

    /**
     * Report a secure socket, at any nesting depth within the authentication configuration, whose validation has been
     * disabled.
     * <p>
     * The clients that fetch tokens and JWKS documents carry their own secure socket, separate from the one on the
     * client or listener that uses them. Disabling validation there means the identity provider's response is
     * accepted from any host able to answer, which undermines every authentication decision made from it.
     *
     * @param authConfig the authentication configuration record
     * @param reporter   static code analysis reporter
     * @param document   the document being analyzed
     * @param locator    maps the offending node to the location to report at
     */
    public static void reportDisabledTlsValidation(MappingConstructorExpressionNode authConfig, Reporter reporter,
                                                   Document document, Function<Node, Location> locator) {
        reportDisabledTlsValidation(authConfig, reporter, document, locator, 0);
    }

    private static void reportDisabledTlsValidation(MappingConstructorExpressionNode config, Reporter reporter,
                                                    Document document, Function<Node, Location> locator,
                                                    int depth) {
        if (depth > MAX_SECURE_SOCKET_DEPTH) {
            return;
        }
        for (MappingFieldNode field : config.fields()) {
            if (field.kind() != SyntaxKind.SPECIFIC_FIELD) {
                continue;
            }
            SpecificFieldNode specificField = (SpecificFieldNode) field;
            Optional<ExpressionNode> value = specificField.valueExpr();
            if (value.isEmpty()
                    || !(getEffectiveExpression(value.get()) instanceof MappingConstructorExpressionNode nested)) {
                continue;
            }
            if (HttpStaticAnalysisUtils.matchesFieldName(specificField.fieldName(), SECURE_SOCKET, false)) {
                reportIfValidationDisabled(nested, reporter, document, locator);
            }
            reportDisabledTlsValidation(nested, reporter, document, locator, depth + 1);
        }
    }

    private static void reportIfValidationDisabled(MappingConstructorExpressionNode secureSocket, Reporter reporter,
                                                   Document document, Function<Node, Location> locator) {
        Optional<SpecificFieldNode> disable = findSpecificField(secureSocket, DISABLE);
        if (disable.isEmpty() || disable.get().valueExpr().isEmpty()) {
            return;
        }
        if (getBooleanLiteralValue(disable.get().valueExpr().get()).orElse(false)) {
            String field = ScanToolCompatibility.code(disable.get());
            ScanToolCompatibility.reportIssue(reporter, document, locator.apply(disable.get()),
                    AVOID_DISABLED_AUTH_PROVIDER_TLS.getId(), DISABLED_TLS_MESSAGE, field, DISABLED_TLS_HINT, field);
        }
    }

    /**
     * Report a listener authentication configuration that carries no {@code scopes}.
     * <p>
     * Without scopes the service authenticates the caller and then authorizes every caller it managed to
     * authenticate, so any valid credential issued by the provider grants full access. That is authentication
     * standing in for authorization, which it cannot do.
     *
     * @param authConfig the listener authentication configuration record
     * @param reporter   static code analysis reporter
     * @param document   the document being analyzed
     */
    public static void reportMissingScopes(MappingConstructorExpressionNode authConfig, Reporter reporter,
                                           Document document) {
        if (findSpecificField(authConfig, SCOPES).isEmpty() && !hasUnresolvableFields(authConfig)) {
            ScanToolCompatibility.reportIssue(reporter, document, authConfig.location(),
                    ENSURE_AUTHORIZATION_SCOPES.getId(), SCOPES_MESSAGE, SCOPES, SCOPES_HINT, SCOPES);
        }
    }

    /**
     * Report a listener authentication configuration whose JWT validator omits a verification step.
     * <p>
     * A listener authentication configuration nests its provider under a named field, so the checks apply to the
     * {@code jwtValidatorConfig} record rather than to the entry that carries it. That field also identifies the
     * provider outright, since no other listener authentication configuration declares it.
     *
     * @param authConfig the listener authentication configuration record
     * @param reporter   static code analysis reporter
     * @param document   the document being analyzed
     */
    public static void reportUnverifiedJwt(MappingConstructorExpressionNode authConfig, Reporter reporter,
                                           Document document) {
        getNestedMapping(authConfig, JWT_VALIDATOR_CONFIG).ifPresent(validatorConfig ->
                reportUnverifiedJwtValidator(validatorConfig, reporter, document, Node::location));
    }

    /**
     * Report a JWT validator configuration that omits a verification step.
     * <p>
     * {@code signatureConfig}, {@code issuer} and {@code audience} are all optional, and each one that is left out
     * removes a check rather than defaulting to a safe value. With no {@code signatureConfig} the signature is never
     * verified at all, so any self-signed token is accepted; with no {@code issuer} or {@code audience} a token
     * genuinely issued for a different service is accepted here.
     *
     * @param validatorConfig the JWT validator configuration record
     * @param reporter        static code analysis reporter
     * @param document        the document being analyzed
     * @param locator         maps the offending node to the location to report at
     */
    public static void reportUnverifiedJwtValidator(MappingConstructorExpressionNode validatorConfig,
                                                    Reporter reporter, Document document,
                                                    Function<Node, Location> locator) {
        if (hasUnresolvableFields(validatorConfig)) {
            return;
        }
        String[] missing = Stream.of(SIGNATURE_CONFIG, ISSUER, AUDIENCE)
                .filter(field -> findSpecificField(validatorConfig, field).isEmpty())
                .toArray(String[]::new);
        if (missing.length == 0) {
            return;
        }
        String checks = missing.length == 1 ? "that check" : "those checks";
        ScanToolCompatibility.reportIssue(reporter, document, locator.apply(validatorConfig),
                ENSURE_JWT_VERIFICATION.getId(),
                String.format(JWT_MESSAGE, ScanToolCompatibility.quotedList(missing.length, "or"), checks), missing,
                String.format(JWT_HINT, ScanToolCompatibility.quotedList(missing.length, "and")), missing);
    }
}
