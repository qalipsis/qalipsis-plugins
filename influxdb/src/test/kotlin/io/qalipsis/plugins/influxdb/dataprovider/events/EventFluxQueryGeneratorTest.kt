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

package io.qalipsis.plugins.influxdb.dataprovider.events

import assertk.all
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.doesNotContain
import assertk.assertions.isEqualTo
import assertk.assertions.prop
import io.qalipsis.api.query.QueryAggregationOperator
import io.qalipsis.api.query.QueryClause
import io.qalipsis.api.query.QueryClauseOperator
import io.qalipsis.api.query.QueryDescription
import io.qalipsis.plugins.influxdb.dataprovider.DataType
import io.qalipsis.plugins.influxdb.dataprovider.InfluxDbPreparedQuery
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class EventFluxQueryGeneratorTest {

    private val generator = EventFluxQueryGenerator()

    @Test
    fun `given a count without field when preparing then the records are pivoted and counted per campaign`() {
        val query = generator.prepareQuery(
            QueryDescription(QueryClause("name", QueryClauseOperator.IS, "my-event"), QueryClause("tags.step", QueryClauseOperator.IS, "s1"))
        )

        assertThat(query).all {
            prop(InfluxDbPreparedQuery::version).isEqualTo(InfluxDbPreparedQuery.CURRENT_VERSION)
            prop(InfluxDbPreparedQuery::dataType).isEqualTo(DataType.EVENT)
        }
        assertThat(query.aggregationQuery).isEqualTo(
            """
            from(bucket: %bucket%)
              |> range(start: %start%, stop: %stop%)
              %context-filters%
              |> filter(fn: (r) => (r["_measurement"] == "my-event") and (r["step"] == "s1"))
              |> pivot(rowKey: ["_time"], columnKey: ["_field"], valueColumn: "_value")
              |> map(fn: (r) => ({_time: r["_time"], campaign: r["campaign"], _value: 1.0}))
              |> group(columns: ["campaign"])
              |> aggregateWindow(every: %every%, fn: count, createEmpty: false, timeSrc: "_start")
              |> keep(columns: ["_time", "campaign", "_value"])
              |> group()
              |> sort(columns: ["campaign", "_time"])
            """.trimIndent()
        )
    }

    @Test
    fun `given an aggregation of a field without field filter when preparing then the field is selected without pivot`() {
        val query = generator.prepareQuery(QueryDescription(fieldName = "number", aggregationOperation = QueryAggregationOperator.AVERAGE))

        assertThat(query.aggregationQuery).all {
            doesNotContain("pivot")
            contains("""|> filter(fn: (r) => r["_field"] == "number")""")
            contains("""_value: float(v: r["_value"])""")
            contains("fn: mean,")
        }
    }

    @Test
    fun `given filters on fields when preparing then they apply after the pivot in all the queries`() {
        val query = generator.prepareQuery(
            QueryDescription(
                filters = listOf(QueryClause("number", QueryClauseOperator.IS_LOWER_THAN, "10")),
                fieldName = "duration_nanos",
                aggregationOperation = QueryAggregationOperator.MAX
            )
        )

        val fieldFilter = """|> filter(fn: (r) => (exists r["number"] and (float(v: r["number"]) < 10.0)) and exists r["duration_nanos"])"""
        assertThat(query.aggregationQuery).all {
            contains(fieldFilter)
            contains("""_value: float(v: r["duration_nanos"])""")
            contains("fn: max,")
        }
        assertThat(query.countQuery).all {
            contains(fieldFilter)
            contains("""|> map(fn: (r) => ({r with number: if exists r["number"] then string(v: r["number"]) else ""}))""")
            contains("""|> count(column: "_measurement")""")
        }
        assertThat(query.retrievalQuery).all {
            contains(fieldFilter)
            contains("""|> sort(columns: ["_time"], desc: %descending%)""")
            contains("|> limit(n: %limit%, offset: %offset%)")
        }
    }

    @Test
    fun `given all the aggregation operators when preparing then each is translated`() {
        val expectedFunctions = mapOf(
            QueryAggregationOperator.AVERAGE to "fn: mean,",
            QueryAggregationOperator.MAX to "fn: max,",
            QueryAggregationOperator.MIN to "fn: min,",
            QueryAggregationOperator.SUM to "fn: sum,",
            QueryAggregationOperator.STANDARD_DEVIATION to "fn: stddev,",
            QueryAggregationOperator.COUNT to "fn: count,",
            QueryAggregationOperator.PERCENTILE_99_9 to "quantile(q: 0.999, method: \"estimate_tdigest\"",
            QueryAggregationOperator.PERCENTILE_99 to "quantile(q: 0.99, method: \"estimate_tdigest\"",
            QueryAggregationOperator.PERCENTILE_75 to "quantile(q: 0.75, method: \"estimate_tdigest\""
        )

        QueryAggregationOperator.values().forEach { operator ->
            val query = generator.prepareQuery(QueryDescription(fieldName = "number", aggregationOperation = operator))
            assertThat(query.aggregationQuery, "$operator").contains(expectedFunctions.getValue(operator))
        }
    }

    @Test
    fun `given an unknown or non numeric field when preparing then it fails`() {
        assertThrows<IllegalArgumentException> { generator.prepareQuery(QueryDescription(fieldName = "unknown")) }
        assertThrows<IllegalArgumentException> {
            generator.prepareQuery(QueryDescription(fieldName = "message", aggregationOperation = QueryAggregationOperator.SUM))
        }
        assertThrows<IllegalArgumentException> { generator.prepareQuery(QueryDescription(aggregationOperation = QueryAggregationOperator.SUM)) }
    }

    @Test
    fun `given a count of a textual field when preparing then the records having the field are counted`() {
        val query = generator.prepareQuery(QueryDescription(fieldName = "message"))

        assertThat(query.aggregationQuery).all {
            contains("""|> filter(fn: (r) => r["_field"] == "message")""")
            contains("_value: 1.0")
        }
    }
}
