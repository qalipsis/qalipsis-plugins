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

package io.qalipsis.plugins.influxdb.dataprovider.meters

import assertk.all
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.doesNotContain
import assertk.assertions.isEqualTo
import io.qalipsis.api.query.QueryAggregationOperator
import io.qalipsis.api.query.QueryClause
import io.qalipsis.api.query.QueryClauseOperator
import io.qalipsis.api.query.QueryDescription
import io.qalipsis.plugins.influxdb.dataprovider.DataType
import io.qalipsis.plugins.influxdb.dataprovider.MeasurementNameCodec
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class MeterFluxQueryGeneratorTest {

    private val generator = MeterFluxQueryGenerator(MeasurementNameCodec(prefix = "qalipsis.", normalizeNames = true))

    @Test
    fun `given a field when preparing then the raw values are returned with their scope`() {
        val query = generator.prepareQuery(
            QueryDescription(fieldName = "percentile_99.0", filters = listOf(QueryClause("name", QueryClauseOperator.IS, "My Timer")))
        )

        assertThat(query.dataType).isEqualTo(DataType.METER)
        assertThat(query.aggregationQuery).isEqualTo(
            """
            from(bucket: %bucket%)
              |> range(start: %start%, stop: %stop%)
              %context-filters%
              |> filter(fn: (r) => (r["scope"] == "period" or r["scope"] == "campaign") and (r["_measurement"] == "qalipsis.my-timer"))
              |> filter(fn: (r) => r["_field"] == "percentile_99.0")
              |> map(fn: (r) => ({_time: r["_time"], campaign: r["campaign"], scope: r["scope"], _value: float(v: r["_value"])}))
              |> group()
              |> sort(columns: ["campaign", "_time"])
            """.trimIndent()
        )
    }

    @Test
    fun `given no field when preparing then the records are returned without value`() {
        val query = generator.prepareQuery(QueryDescription())

        assertThat(query.aggregationQuery).all {
            contains("pivot")
            contains("""|> map(fn: (r) => ({_time: r["_time"], campaign: r["campaign"], scope: r["scope"]}))""")
            doesNotContain("aggregateWindow")
        }
        assertThat(query.retrievalQuery).doesNotContain("string(v:")
    }

    @Test
    fun `given invalid fields when preparing then it fails`() {
        assertThrows<IllegalArgumentException> { generator.prepareQuery(QueryDescription(fieldName = "sum")) }
        assertThrows<IllegalArgumentException> { generator.prepareQuery(QueryDescription(aggregationOperation = QueryAggregationOperator.MAX)) }
    }

    @Test
    fun `given the meter fields when checking them then the statistics and percentiles are recognized`() {
        assertThat(MeterFluxQueryGenerator.FIELDS.map { it.name })
            .isEqualTo(listOf("count", "max", "mean", "total", "total_time", "value"))
        assertThat(MeterFluxQueryGenerator.isMeterField("percentile_75.0")).isEqualTo(true)
        assertThat(MeterFluxQueryGenerator.isMeterField("step")).isEqualTo(false)
    }
}
