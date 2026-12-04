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
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.containsOnly
import assertk.assertions.isEmpty
import io.qalipsis.api.report.TimeSeriesEvent
import io.qalipsis.api.report.TimeSeriesMeter
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import org.junit.jupiter.api.Test

internal class GraphiteRecordConverterTest {

    private val t0 = Instant.parse("2026-01-01T10:00:00Z")

    private val converter = GraphiteRecordConverter("qalipsis.")

    private val scope = GraphiteExecutionScope(
        "tenant", setOf("Camp-1"), setOf("My-Scenario"), emptySet(), GraphiteDataType.EVENT,
        t0, t0.plusSeconds(60), Duration.ofSeconds(10)
    )

    private fun series(tags: Map<String, String>, vararg points: Pair<Long, Double>) =
        GraphiteRenderedSeries("", tags, points.map { (offset, value) -> listOf(value, (t0.epochSecond + offset).toDouble()) })

    @Test
    internal fun `given series of events when converting them then each point in the scope is an event`() {
        val tags = mapOf(
            "name" to "qalipsis.my.event", "tenant" to "tenant", "campaign" to "camp-1", "scenario" to "my-scenario",
            "level" to "info", "step" to "my-step"
        )

        val events = converter.convertEvents(listOf(series(tags, 1L to 12.5, 2L to 0.0, 120L to 1.0)), scope)

        assertThat(events).containsExactlyInAnyOrder(
            TimeSeriesEvent(
                name = "my.event", level = "info", timestamp = t0.plusSeconds(1), campaign = "Camp-1",
                scenario = "My-Scenario", tags = mapOf("step" to "my-step"), number = BigDecimal.valueOf(12.5)
            ),
            TimeSeriesEvent(
                name = "my.event", level = "info", timestamp = t0.plusSeconds(2), campaign = "Camp-1",
                scenario = "My-Scenario", tags = mapOf("step" to "my-step"), number = BigDecimal.valueOf(0.0)
            )
        )
    }

    @Test
    internal fun `given the series of the measurements of a timer when converting them then a meter is rebuilt per timestamp`() {
        val tags = mapOf(
            "name" to "qalipsis.my-timer", "tenant" to "tenant", "campaign" to "camp-1", "scope" to "period",
            "type" to "timer"
        )
        val series = listOf(
            series(tags + ("measurement" to "count"), 1L to 3.0),
            series(tags + ("measurement" to "total_time"), 1L to 1500.0),
            series(tags + ("measurement" to "mean"), 1L to 500.0),
            series(tags + ("measurement" to "max"), 1L to 800.0),
            series(tags + mapOf("measurement" to "percentile", "percentile" to "99.0"), 1L to 790.5)
        )

        val meters = converter.convertMeters(series, scope.resolver)

        assertThat(meters).containsOnly(
            TimeSeriesMeter(
                name = "my-timer", timestamp = t0.plusSeconds(1), type = "timer", tags = mapOf("scope" to "period"),
                campaign = "Camp-1", count = 3, sumDuration = Duration.ofMillis(1500).dividedBy(1000),
                meanDuration = Duration.ofNanos(500_000), maxDuration = Duration.ofNanos(800_000),
                percentileDurations = mapOf("99.0" to Duration.ofNanos(790_500))
            )
        )
    }

    @Test
    internal fun `given the series of a summary and a gauge when converting them then the values are not durations`() {
        val summaryTags = mapOf("name" to "qalipsis.my-summary", "campaign" to "camp-1", "type" to "summary")
        val gaugeTags = mapOf("name" to "qalipsis.my-gauge", "campaign" to "camp-1", "type" to "gauge")
        val series = listOf(
            series(summaryTags + ("measurement" to "total"), 1L to 10.0),
            series(summaryTags + ("measurement" to "max"), 1L to 6.0),
            series(summaryTags + mapOf("measurement" to "percentile", "percentile" to "75.0"), 1L to 5.0),
            series(gaugeTags + ("measurement" to "value"), 1L to 2.0, 2L to 3.0)
        )

        val meters = converter.convertMeters(series, scope.resolver)

        assertThat(meters).containsExactlyInAnyOrder(
            TimeSeriesMeter(
                name = "my-summary", timestamp = t0.plusSeconds(1), type = "summary", campaign = "Camp-1",
                sum = BigDecimal.valueOf(10.0), max = BigDecimal.valueOf(6.0),
                other = mapOf("percentile_75.0" to BigDecimal.valueOf(5.0))
            ),
            TimeSeriesMeter(
                name = "my-gauge", timestamp = t0.plusSeconds(1), type = "gauge", campaign = "Camp-1",
                value = BigDecimal.valueOf(2.0)
            ),
            TimeSeriesMeter(
                name = "my-gauge", timestamp = t0.plusSeconds(2), type = "gauge", campaign = "Camp-1",
                value = BigDecimal.valueOf(3.0)
            )
        )
    }

    @Test
    internal fun `given a field when converting meters then only the meters with a value for the field are kept`() {
        val summaryTags = mapOf("name" to "qalipsis.my-summary", "campaign" to "camp-1", "type" to "summary")
        val gaugeTags = mapOf("name" to "qalipsis.my-gauge", "campaign" to "camp-1", "type" to "gauge")
        val series = listOf(
            series(summaryTags + ("measurement" to "total"), 1L to 10.0),
            series(summaryTags + mapOf("measurement" to "percentile", "percentile" to "75.0"), 1L to 5.0),
            series(gaugeTags + ("measurement" to "value"), 1L to 2.0)
        )

        assertThat(converter.convertMeters(series, scope.resolver, "sum").map { it.name }).containsOnly("my-summary")
        assertThat(converter.convertMeters(series, scope.resolver, "percentile_75.0").map { it.name }).containsOnly("my-summary")
        assertThat(converter.convertMeters(series, scope.resolver, "value").map { it.name }).containsOnly("my-gauge")
        assertThat(converter.convertMeters(series, scope.resolver, "count")).isEmpty()
        assertThat(converter.convertMeters(series, scope.resolver) { it > t0.plusSeconds(1) }).isEmpty()
    }

    @Test
    internal fun `given series with the original values of the scenario and step when converting meters then the original names are restored`() {
        val tags = mapOf(
            "name" to "qalipsis.my-counter", "campaign" to "camp-1", "type" to "counter", "scope" to "campaign",
            "scenario" to "scenario-a", "scenario-original" to "%53cenario-%41",
            "step" to "step-one", "step-original" to "%53tep%20%4fne%3b%c3%a9"
        )

        val meters = converter.convertMeters(listOf(series(tags + ("measurement" to "count"), 1L to 3.0)), TagValuesResolver(setOf("Camp-1"), emptySet()))

        assertThat(meters).containsOnly(
            TimeSeriesMeter(
                name = "my-counter", timestamp = t0.plusSeconds(1), type = "counter", campaign = "Camp-1",
                scenario = "Scenario-A", tags = mapOf("scope" to "campaign", "step" to "Step One;\u00e9"), count = 3
            )
        )
    }

    @Test
    internal fun `given series without the original values when converting meters then the names of the context or the stored ones are used`() {
        val tags = mapOf(
            "name" to "qalipsis.my-counter", "campaign" to "camp-1", "type" to "counter", "scenario" to "my-scenario",
            "step" to "step-one", "measurement" to "count"
        )
        val series = listOf(series(tags, 1L to 3.0))

        assertThat(converter.convertMeters(series, scope.resolver).map { it.scenario to it.tags })
            .containsOnly("My-Scenario" to mapOf("step" to "step-one"))
        assertThat(converter.convertMeters(series, TagValuesResolver(setOf("Camp-1"), emptySet())).map { it.scenario to it.tags })
            .containsOnly("my-scenario" to mapOf("step" to "step-one"))
    }
}
