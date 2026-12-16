/*
 * Copyright (c) 2026, WSO2 LLC. (http://www.wso2.com) All Rights Reserved.
 *
 * WSO2 LLC. licenses this file to you under the Apache License,
 * Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License.
 * You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package io.ballerina.stdlib.http.api.service.signature;

import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertThrows;

/**
 * Tests for the strict parsing of float parameter values.
 */
public class ParamUtilsFloatParsingTest {

    @DataProvider(name = "validFloats")
    public Object[][] validFloats() {
        return new Object[][]{{"1", 1.0}, {"+1", 1.0}, {"-1.5", -1.5}, {".5", 0.5}, {"2e3", 2000.0},
                {"-.5E-1", -0.05}, {"0", 0.0}, {"10", 10.0}, {"0.5", 0.5}, {"10.25e1", 102.5},
                {"01.5", 1.5}, {"00.5", 0.5}, {"01", 1.0}, {"-007", -7.0}};
    }

    @Test(dataProvider = "validFloats", description = "A decimal floating-point literal is accepted")
    public void testValidFloats(String text, double expected) {
        assertEquals(ParamUtils.parseFloat(text), expected);
    }

    @DataProvider(name = "invalidFloats")
    public Object[][] invalidFloats() {
        return new Object[][]{{"1.5d"}, {"2f"}, {"0x1p3"}, {"NaN"}, {"Infinity"}, {"-Infinity"}, {" 1"}, {"1 "},
                {"1."}, {"1_0"}, {"1e"}, {"e1"}, {""},
                {"."}, {"+"}, {"1e999"}, {"١"}};
    }

    @Test(description = "A long run of digits followed by an invalid character is rejected without backtracking",
            timeOut = 5000)
    public void testLongInvalidFloat() {
        assertThrows(IllegalArgumentException.class, () -> ParamUtils.parseFloat("1".repeat(20000) + "x"));
    }

    @Test(dataProvider = "invalidFloats", description = "Anything else is rejected")
    public void testInvalidFloats(String text) {
        assertThrows(IllegalArgumentException.class, () -> ParamUtils.parseFloat(text));
    }
}
