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

package io.qalipsis.plugins.graphite.monitoring.provider

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isCloseTo
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import io.qalipsis.api.query.QueryAggregationOperator
import io.qalipsis.api.report.TimeSeriesAggregationResult
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import kotlin.math.sqrt
import org.junit.jupiter.api.Test

internal class GraphiteAggregationCalculatorTest {

    private val t0 = Instant.parse("2026-01-01T10:00:00Z")

    private val scope = GraphiteExecutionScope(
        "tenant", setOf("Camp-1", "Camp-2"), emptySet(), emptySet(), GraphiteDataType.EVENT,
        t0, t0.plusSeconds(60), Duration.ofSeconds(10)
    )

    private fun series(tags: Map<String, String>, vararg points: Pair<Long, Double?>) =
        GraphiteRenderedSeries("", tags, points.map { (offset, value) -> listOf(value, (t0.epochSecond + offset).toDouble()) })

    private fun result(campaign: String, offset: Long, elapsed: Long, value: Double?) = TimeSeriesAggregationResult(
        t0.plusSeconds(offset), Duration.ofSeconds(elapsed), campaign, value?.let { BigDecimal.valueOf(it) }
    )

    @Test
    internal fun `given a count by campaign when aggregating events then the results are sorted with the elapsed time per campaign`() {
        val counts = listOf(
            series(mapOf("campaign" to "camp-2"), 20L to 4.0, 10L to 1.0),
            series(mapOf("campaign" to "camp-1"), 10L to 3.0, 20L to null, 30L to 2.0)
        )

        val values = GraphiteAggregationCalculator.aggregateEvents(
            QueryAggregationOperator.COUNT, mapOf(AggregationComponent.COUNT to counts), scope
        )

        assertThat(values.summary).isNull()
        assertThat(values.values).containsExactly(
            result("Camp-1", 10, 0, 3.0),
            result("Camp-1", 30, 20, 2.0),
            result("Camp-2", 10, 0, 1.0),
            result("Camp-2", 20, 10, 4.0)
        )
    }

    @Test
    internal fun `given sums and counts when aggregating an average then the average of each bucket is computed`() {
        val components = mapOf(
            AggregationComponent.SUM to listOf(series(mapOf("campaign" to "camp-1"), 10L to 9.0, 20L to 4.0)),
            AggregationComponent.COUNT to listOf(series(mapOf("campaign" to "camp-1"), 10L to 3.0, 20L to 2.0))
        )

        val values = GraphiteAggregationCalculator.aggregateEvents(QueryAggregationOperator.AVERAGE, components, scope)

        assertThat(values.values).containsExactly(result("Camp-1", 10, 0, 3.0), result("Camp-1", 20, 10, 2.0))
    }

    @Test
    internal fun `given sums, counts and sums of squares when aggregating a standard deviation then the sample deviation is computed`() {
        // Values 2, 4, 9 in the first bucket and 5 alone in the second one.
        val components = mapOf(
            AggregationComponent.SUM to listOf(series(mapOf("campaign" to "camp-1"), 10L to 15.0, 20L to 5.0)),
            AggregationComponent.COUNT to listOf(series(mapOf("campaign" to "camp-1"), 10L to 3.0, 20L to 1.0)),
            AggregationComponent.SUM_OF_SQUARES to listOf(series(mapOf("campaign" to "camp-1"), 10L to 101.0, 20L to 25.0))
        )

        val values = GraphiteAggregationCalculator.aggregateEvents(
            QueryAggregationOperator.STANDARD_DEVIATION, components, scope
        )

        assertThat(values.values).containsExactly(
            result("Camp-1", 10, 0, sqrt((101.0 - 15.0 * 15.0 / 3) / 2)),
            result("Camp-1", 20, 10, null)
        )
    }

    @Test
    internal fun `given raw points when aggregating a percentile then the points are bucketed by campaign`() {
        val raw = listOf(
            series(mapOf("campaign" to "camp-1", "minion" to "a"), 11L to 1.0, 12L to 2.0, 21L to 7.0),
            series(mapOf("campaign" to "camp-1", "minion" to "b"), 13L to 3.0, 14L to 4.0, 15L to 5.0),
            series(mapOf("campaign" to "camp-1", "minion" to "c"), -5L to 100.0)
        )

        val values = GraphiteAggregationCalculator.aggregateEvents(
            QueryAggregationOperator.PERCENTILE_75, mapOf(AggregationComponent.RAW to raw), scope
        )

        assertThat(values.values).containsExactly(result("Camp-1", 10, 0, 4.0), result("Camp-1", 20, 10, 7.0))
    }

    @Test
    internal fun `given values when computing percentiles then the ranks are interpolated`() {
        val values = listOf(15.0, 20.0, 35.0, 40.0, 50.0)

        assertThat(GraphiteAggregationCalculator.percentile(values, 0.75)).isEqualTo(BigDecimal.valueOf(40.0))
        assertThat(GraphiteAggregationCalculator.percentile(values, 0.99)!!.toDouble()).isCloseTo(49.6, 1e-9)
        assertThat(GraphiteAggregationCalculator.percentile(listOf(3.0), 0.999)).isEqualTo(BigDecimal.valueOf(3.0))
        assertThat(GraphiteAggregationCalculator.percentile(emptyList(), 0.75)).isNull()
    }

    @Test
    internal fun `given meters of both scopes when aggregating then the campaign scope is the summary`() {
        val meters = listOf(
            series(mapOf("campaign" to "camp-1", "scope" to "period"), 12L to 1.0, 22L to 2.0, 120L to 9.0),
            series(mapOf("campaign" to "camp-1", "scope" to "campaign"), 25L to 3.0),
            series(mapOf("campaign" to "camp-2", "scope" to "period"), 5L to 4.0)
        )

        val values = GraphiteAggregationCalculator.aggregateMeters(meters, scope)

        assertThat(values.values).containsExactly(
            result("Camp-1", 12, 0, 1.0),
            result("Camp-1", 22, 10, 2.0),
            result("Camp-2", 5, 0, 4.0)
        )
        assertThat(values.summary).isEqualTo(result("Camp-1", 25, 0, 3.0))
    }
}
