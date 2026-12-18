/*
 * Copyright (c) 2026, WSO2 LLC. (http://www.wso2.org)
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
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package io.ballerina.stdlib.http.compiler.staticcodeanalyzer;

import io.ballerina.compiler.syntax.tree.Node;
import io.ballerina.projects.Document;
import io.ballerina.scan.IssueDetails;
import io.ballerina.scan.Reporter;
import io.ballerina.tools.diagnostics.Location;

import java.io.PrintStream;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Reports issues with the scan tool API that is available. {@code bal scan} runs the analyzers with the scan tool the
 * user has installed, which can be older than the one this plugin is built with. This is the only class that uses
 * {@code IssueDetails}, which scan tools older than 1.0.0 do not have.
 */
public final class ScanToolCompatibility {

    // Builds before scan tool 1.0.0 was released have IssueDetails, but not the methods that quote code
    static final String ISSUE_DETAILS_BUILDER_CLASS = "io.ballerina.scan.IssueDetails$Builder";
    static final String OUTDATED_SCAN_TOOL_WARNING = "warning: [ballerina/http] scan tool 1.0.0 or later is needed " +
            "to show the message and hint of each HTTP scan issue; run 'bal tool update scan' to update it";

    private static final boolean ISSUE_DETAILS_SUPPORTED = isIssueDetailsAvailable(Reporter.class.getClassLoader());
    private static final AtomicBoolean WARNED = new AtomicBoolean();
    private static final PrintStream ERROR_STREAM = System.err;

    private ScanToolCompatibility() {
    }

    /**
     * Prints a warning, once per run, when the scan tool is older than 1.0.0.
     */
    public static void warnIfOutdated() {
        if (!ISSUE_DETAILS_SUPPORTED && WARNED.compareAndSet(false, true)) {
            ERROR_STREAM.println(OUTDATED_SCAN_TOOL_WARNING);
        }
    }

    /**
     * Reports an issue with a message and a hint that each quote a piece of code.
     * <p>
     * The scan tool sets each only when its code can be quoted; otherwise the issue uses the one of its rule in
     * {@code rules.json}. A scan tool older than 1.0.0 takes neither, so the issue then uses both of its rule.
     *
     * @param reporter      the reporter of the scan tool
     * @param document      the document of the issue
     * @param location      the location to report at
     * @param ruleId        the rule reporting the issue
     * @param messageFormat the message, with a {@code %s} for its code
     * @param messageCode   the code the message quotes
     * @param hintFormat    the hint, with a {@code %s} for its code
     * @param hintCode      the code the hint quotes
     */
    public static void reportIssue(Reporter reporter, Document document, Location location, int ruleId,
                                   String messageFormat, String messageCode, String hintFormat, String hintCode) {
        reportIssue(reporter, document, location, ruleId, messageFormat, new String[]{messageCode}, hintFormat,
                new String[]{hintCode});
    }

    /**
     * Reports an issue with a message and a hint that each quote several pieces of code.
     *
     * @param reporter      the reporter of the scan tool
     * @param document      the document of the issue
     * @param location      the location to report at
     * @param ruleId        the rule reporting the issue
     * @param messageFormat the message, with a {@code %s} for each of its codes
     * @param messageCodes  the codes the message quotes
     * @param hintFormat    the hint, with a {@code %s} for each of its codes
     * @param hintCodes     the codes the hint quotes
     */
    public static void reportIssue(Reporter reporter, Document document, Location location, int ruleId,
                                   String messageFormat, String[] messageCodes, String hintFormat,
                                   String[] hintCodes) {
        if (!ISSUE_DETAILS_SUPPORTED) {
            reporter.reportIssue(document, location, ruleId);
            return;
        }
        reporter.reportIssue(document, location, ruleId, IssueDetails.builder()
                .message(messageFormat, messageCodes)
                .hint(hintFormat, hintCodes)
                .build());
    }

    /**
     * Returns a list of quoted code placeholders, such as {@code `%s`, `%s` and `%s`}.
     *
     * @param count       the number of placeholders
     * @param conjunction the word before the last one, such as {@code and}
     * @return the list
     */
    public static String quotedList(int count, String conjunction) {
        if (count == 1) {
            return "`%s`";
        }
        return String.join(", ", Collections.nCopies(count - 1, "`%s`")) + " " + conjunction + " `%s`";
    }

    /**
     * Returns the source of a node to quote in a message or a hint, without the whitespace and comments around it.
     *
     * @param node the node
     * @return its source
     */
    public static String code(Node node) {
        String source = node.toSourceCode();
        int start = node.textRange().startOffset() - node.textRangeWithMinutiae().startOffset();
        return source.substring(start, start + node.textRange().length());
    }

    static boolean isIssueDetailsAvailable(ClassLoader classLoader) {
        try {
            Class.forName(ISSUE_DETAILS_BUILDER_CLASS, false, classLoader)
                    .getMethod("message", String.class, String[].class);
            return true;
        } catch (ClassNotFoundException | NoSuchMethodException e) {
            return false;
        }
    }
}
