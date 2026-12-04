/*
 * QALIPSIS
 * Copyright (C) 2026 AERIS IT Solutions GmbH
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package io.qalipsis.plugins.influxdb.dataprovider

import assertk.assertThat
import assertk.assertions.isEqualTo
import io.qalipsis.api.query.QueryClauseOperator
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class FluxClauseTranslatorTest {

    private val translator = FluxClauseTranslator(MeasurementNameCodec(prefix = "q.", normalizeNames = true))

    @Test
    fun `given tag clauses when translating then all the operators are supported and the negations require the tag`() {
        val expectations = mapOf(
            QueryClauseOperator.IS to """(r["k"] == "a b" or r["k"] == "a\\ b")""",
            QueryClauseOperator.IS_NOT to """(exists r["k"] and (r["k"] != "a b" and r["k"] != "a\\ b"))""",
            QueryClauseOperator.IS_IN to """(r["k"] == "a" or r["k"] == "b")""",
            QueryClauseOperator.IS_NOT_IN to """(exists r["k"] and (r["k"] != "a" and r["k"] != "b"))""",
            QueryClauseOperator.IS_LIKE to """(r["k"] =~ /(?i)^a.*$/ or r["k"] =~ /(?i)^b$/)""",
            QueryClauseOperator.IS_NOT_LIKE to """(exists r["k"] and (r["k"] !~ /(?i)^a.*$/ and r["k"] !~ /(?i)^b$/))""",
            QueryClauseOperator.IS_GREATER_THAN to """(r["k"] > "a")""",
            QueryClauseOperator.IS_LOWER_THAN to """(r["k"] < "a")""",
            QueryClauseOperator.IS_GREATER_OR_EQUAL_TO to """(r["k"] >= "a")""",
            QueryClauseOperator.IS_LOWER_OR_EQUAL_TO to """(r["k"] <= "a")"""
        )
        val values = mapOf(
            QueryClauseOperator.IS to "a b", QueryClauseOperator.IS_NOT to "a b",
            QueryClauseOperator.IS_IN to "a, b", QueryClauseOperator.IS_NOT_IN to "a,b",
            QueryClauseOperator.IS_LIKE to "a*,b", QueryClauseOperator.IS_NOT_LIKE to "a%, b"
        )

        QueryClauseOperator.values().forEach { operator ->
            assertThat(translator.translate("k", ColumnKind.TAG, operator, values[operator] ?: "a"), "$operator")
                .isEqualTo(expectations.getValue(operator))
        }
    }

    @Test
    fun `given a numeric field clause when translating then the values are compared as floats when the field exists`() {
        assertThat(translator.translate("number", ColumnKind.NUMBER_FIELD, QueryClauseOperator.IS_GREATER_THAN, "15"))
            .isEqualTo("""(exists r["number"] and (float(v: r["number"]) > 15.0))""")
        assertThat(translator.translate("number", ColumnKind.NUMBER_FIELD, QueryClauseOperator.IS_IN, "1,2.5"))
            .isEqualTo("""(exists r["number"] and (float(v: r["number"]) == 1.0 or float(v: r["number"]) == 2.5))""")
    }

    @Test
    fun `given a boolean or string field clause when translating then the values are typed`() {
        assertThat(translator.translate("boolean", ColumnKind.BOOLEAN_FIELD, QueryClauseOperator.IS_NOT, "true"))
            .isEqualTo("""(exists r["boolean"] and (r["boolean"] != true))""")
        assertThat(translator.translate("message", ColumnKind.STRING_FIELD, QueryClauseOperator.IS_LIKE, "*error*"))
            .isEqualTo("""(exists r["message"] and (r["message"] =~ /(?i)^.*error.*$/))""")
    }

    @Test
    fun `given a name clause when translating then the measurement is encoded`() {
        assertThat(translator.translate("name", ColumnKind.MEASUREMENT, QueryClauseOperator.IS, "My Timer"))
            .isEqualTo("""(r["_measurement"] == "q.my-timer")""")
        assertThat(translator.translate("name", ColumnKind.MEASUREMENT, QueryClauseOperator.IS_LIKE, "my*"))
            .isEqualTo("""(r["_measurement"] =~ /(?i)^q\x2emy.*$/)""")
    }

    @Test
    fun `given incompatible values or operators when translating then it fails explicitly`() {
        assertThrows<IllegalArgumentException> { translator.translate("number", ColumnKind.NUMBER_FIELD, QueryClauseOperator.IS, "abc") }
        assertThrows<IllegalArgumentException> { translator.translate("number", ColumnKind.NUMBER_FIELD, QueryClauseOperator.IS_LIKE, "1*") }
        assertThrows<IllegalArgumentException> { translator.translate("boolean", ColumnKind.BOOLEAN_FIELD, QueryClauseOperator.IS_GREATER_THAN, "true") }
        assertThrows<IllegalArgumentException> { translator.translate("k", ColumnKind.TAG, QueryClauseOperator.IS_IN, " , ") }
    }
}
