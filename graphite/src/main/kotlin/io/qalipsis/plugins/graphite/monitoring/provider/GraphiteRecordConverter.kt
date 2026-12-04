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

import io.qalipsis.api.meters.MeterType
import io.qalipsis.api.meters.Statistic
import io.qalipsis.api.report.TimeSeriesEvent
import io.qalipsis.api.report.TimeSeriesMeter
import io.qalipsis.plugins.graphite.client.codecs.GraphiteOriginalValues
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteMeterQueryGenerator.Companion.MEASUREMENTS_BY_FIELD
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteMeterQueryGenerator.Companion.MEASUREMENT_TAG
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteMeterQueryGenerator.Companion.PERCENTILE_FIELD_PREFIX
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteMeterQueryGenerator.Companion.PERCENTILE_TAG
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteMeterQueryGenerator.Companion.TYPE_TAG
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteMeterQueryGenerator.Companion.percentileField
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteTagExpressions.CAMPAIGN_TAG
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteTagExpressions.NAME_TAG
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteTagExpressions.SCENARIO_TAG
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteTagExpressions.TENANT_TAG
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong

/**
 * Converter of the series rendered by Graphite into records of events and meters.
 *
 * Graphite only stores numbers: an event record only carries its numeric value - 0 for the events without
 * numeric value - and its tags; a meter record is rebuilt from the series of its distinct measurements.
 *
 * @property prefix prefix of the paths of the series, as configured on the write path
 *
 * @author Eric Jessé
 */
internal class GraphiteRecordConverter(prefix: String) {

    private val sanitizedPrefix = GraphiteTagExpressions.sanitize(prefix)

    /**
     * Converts each point of the [series] contained in the [scope] into a [TimeSeriesEvent].
     */
    fun convertEvents(series: List<GraphiteRenderedSeries>, scope: GraphiteExecutionScope): List<TimeSeriesEvent> =
        series.flatMap { renderedSeries ->
            val tags = renderedSeries.tags
            val otherTags = (tags - EVENT_PROPERTIES_TAGS).takeIf { it.isNotEmpty() }
            renderedSeries.points().filter { (timestamp, _) -> timestamp in scope }.map { (timestamp, value) ->
                TimeSeriesEvent(
                    name = recordName(tags),
                    level = tags[LEVEL_TAG].orEmpty(),
                    timestamp = timestamp,
                    campaign = scope.resolver.campaign(tags[CAMPAIGN_TAG]),
                    scenario = scope.resolver.scenario(tags[SCENARIO_TAG]),
                    tags = otherTags,
                    number = BigDecimal.valueOf(value)
                )
            }
        }

    /**
     * Rebuilds the meters from the series of their measurements, keeping the ones accepted by [timestampFilter]
     * and having a value for the [fieldName], when specified.
     *
     * The original names of the scenarios and steps are restored when published, see [GraphiteOriginalValues];
     * otherwise the scenarios are resolved by the [resolver] and the steps keep their stored names.
     */
    fun convertMeters(
        series: List<GraphiteRenderedSeries>,
        resolver: TagValuesResolver,
        fieldName: String? = null,
        timestampFilter: (Instant) -> Boolean = { true }
    ): List<TimeSeriesMeter> {
        val measurementsByMeterAndTimestamp = series.flatMap { renderedSeries ->
            val meterTags = GraphiteOriginalValues.restore(renderedSeries.tags) - MEASUREMENT_TAGS
            val measurementKey = measurementKey(renderedSeries.tags)
            renderedSeries.points().filter { (timestamp, _) -> timestampFilter(timestamp) }
                .map { (timestamp, value) -> Triple(meterTags, timestamp, measurementKey to value) }
        }.groupBy({ it.first to it.second }, { it.third })
        return measurementsByMeterAndTimestamp
            .mapValues { (_, measurements) -> measurements.toMap() }
            .filterValues { measurements -> fieldName == null || hasField(measurements, fieldName) }
            .map { (meterAndTimestamp, measurements) ->
                convertMeter(meterAndTimestamp.first, meterAndTimestamp.second, measurements, resolver)
            }
    }

    private fun measurementKey(tags: Map<String, String>): String {
        val measurement = tags[MEASUREMENT_TAG].orEmpty()
        return tags[PERCENTILE_TAG]?.takeIf { measurement == Statistic.PERCENTILE.value }?.let(::percentileField)
            ?: measurement
    }

    private fun hasField(measurements: Map<String, Double>, fieldName: String) =
        (MEASUREMENTS_BY_FIELD[fieldName] ?: listOf(fieldName)).any { it in measurements }

    private fun convertMeter(
        tags: Map<String, String>,
        timestamp: Instant,
        measurements: Map<String, Double>,
        resolver: TagValuesResolver
    ): TimeSeriesMeter {
        val type = tags[TYPE_TAG].orEmpty()
        val meter = TimeSeriesMeter(
            name = recordName(tags),
            timestamp = timestamp,
            type = type,
            tags = (tags - METER_PROPERTIES_TAGS).takeIf { it.isNotEmpty() },
            campaign = resolver.campaign(tags[CAMPAIGN_TAG]),
            scenario = resolver.scenario(tags[SCENARIO_TAG]),
            count = measurements[Statistic.COUNT.value]?.roundToLong()
        )
        val percentiles = measurements.filterKeys { it.startsWith(PERCENTILE_FIELD_PREFIX) }
        return if (type == MeterType.TIMER.value) {
            meter.withDurations(measurements, percentiles)
        } else {
            meter.withValues(measurements, percentiles)
        }
    }

    private fun TimeSeriesMeter.withDurations(measurements: Map<String, Double>, percentiles: Map<String, Double>) = copy(
        sumDuration = measurements[Statistic.TOTAL_TIME.value]?.let(::timerDuration),
        meanDuration = measurements[Statistic.MEAN.value]?.let(::timerDuration),
        maxDuration = measurements[Statistic.MAX.value]?.let(::timerDuration),
        percentileDurations = percentiles.map { (key, value) ->
            key.removePrefix(PERCENTILE_FIELD_PREFIX) to timerDuration(value)
        }.toMap().takeIf { it.isNotEmpty() }
    )

    private fun TimeSeriesMeter.withValues(measurements: Map<String, Double>, percentiles: Map<String, Double>) = copy(
        value = measurements[Statistic.VALUE.value]?.let(BigDecimal::valueOf),
        sum = (measurements[Statistic.TOTAL.value] ?: measurements[Statistic.TOTAL_TIME.value])?.let(BigDecimal::valueOf),
        mean = measurements[Statistic.MEAN.value]?.let(BigDecimal::valueOf),
        max = measurements[Statistic.MAX.value]?.let(BigDecimal::valueOf),
        other = percentiles.mapValues { (_, value) -> BigDecimal.valueOf(value) }.takeIf { it.isNotEmpty() }
    )

    private fun recordName(tags: Map<String, String>) = tags[NAME_TAG].orEmpty().removePrefix(sanitizedPrefix)

    /**
     * Converts a duration of a timer, published in [TIMER_UNIT].
     */
    private fun timerDuration(value: Double) = Duration.ofNanos((value * TIMER_UNIT.toNanos(1)).roundToLong())

    private companion object {

        const val LEVEL_TAG = "level"

        val TIMER_UNIT = TimeUnit.MICROSECONDS

        /**
         * Tags converted into properties of the events.
         */
        val EVENT_PROPERTIES_TAGS = setOf(NAME_TAG, TENANT_TAG, CAMPAIGN_TAG, SCENARIO_TAG, LEVEL_TAG)

        /**
         * Tags identifying the measurement of a meter in a series.
         */
        val MEASUREMENT_TAGS = setOf(MEASUREMENT_TAG, PERCENTILE_TAG)

        /**
         * Tags converted into properties of the meters.
         */
        val METER_PROPERTIES_TAGS = setOf(NAME_TAG, TENANT_TAG, CAMPAIGN_TAG, SCENARIO_TAG, TYPE_TAG)
    }
}
