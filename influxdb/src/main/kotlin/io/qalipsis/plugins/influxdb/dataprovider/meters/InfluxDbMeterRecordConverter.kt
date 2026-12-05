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

import com.influxdb.query.FluxRecord
import io.qalipsis.api.meters.MeterType
import io.qalipsis.api.meters.Statistic
import io.qalipsis.api.report.TimeSeriesMeter
import io.qalipsis.plugins.influxdb.dataprovider.InfluxDbRecordConverter
import io.qalipsis.plugins.influxdb.dataprovider.MeasurementNameCodec
import java.math.BigDecimal
import java.time.Duration
import kotlin.math.roundToLong

/**
 * Converter of the pivoted records of meters into [TimeSeriesMeter]s.
 *
 * The values of the timers are recorded in microseconds and converted into [Duration]s.
 *
 * @author Eric Jessé
 */
internal class InfluxDbMeterRecordConverter(
    private val measurementNameCodec: MeasurementNameCodec
) : InfluxDbRecordConverter(
    fieldNames = MeterFluxQueryGenerator::isMeterField,
    hiddenTags = setOf(
        InfluxDbRecordConverter.TENANT_TAG,
        InfluxDbRecordConverter.CAMPAIGN_TAG,
        InfluxDbRecordConverter.SCENARIO_TAG,
        TYPE_TAG
    )
) {

    override fun convert(record: FluxRecord): TimeSeriesMeter {
        val type = tag(record, TYPE_TAG).orEmpty()
        val measures = record.values
            .filter { (key, value) -> MeterFluxQueryGenerator.isMeterField(key) && value is Number }
            .mapValues { (_, value) -> BigDecimal.valueOf((value as Number).toDouble()) }
        val meter = TimeSeriesMeter(
            name = measurementNameCodec.decode(record.measurement.orEmpty()),
            timestamp = requireNotNull(record.time) { "The record has no time" },
            type = type,
            tags = tags(record),
            campaign = tag(record, CAMPAIGN_TAG),
            scenario = tag(record, SCENARIO_TAG),
            count = measures[Statistic.COUNT.value]?.toLong()
        )
        return if (type == MeterType.TIMER.value) withTimerValues(meter, measures) else withValues(meter, measures)
    }

    private fun withTimerValues(meter: TimeSeriesMeter, measures: Map<String, BigDecimal>): TimeSeriesMeter {
        val percentiles = measures.filterKeys { it.startsWith(MeterFluxQueryGenerator.PERCENTILE_PREFIX) }
        return meter.copy(
            sumDuration = measures[Statistic.TOTAL_TIME.value]?.let(::microsToDuration),
            meanDuration = measures[Statistic.MEAN.value]?.let(::microsToDuration),
            maxDuration = measures[Statistic.MAX.value]?.let(::microsToDuration),
            percentileDurations = percentiles
                .map { (key, value) -> key.removePrefix(MeterFluxQueryGenerator.PERCENTILE_PREFIX) to microsToDuration(value) }
                .toMap()
                .takeIf { it.isNotEmpty() },
            other = (measures - TIMER_STATISTICS - percentiles.keys).takeIf { it.isNotEmpty() }
        )
    }

    private fun withValues(meter: TimeSeriesMeter, measures: Map<String, BigDecimal>) = meter.copy(
        sum = measures[Statistic.TOTAL.value],
        mean = measures[Statistic.MEAN.value],
        max = measures[Statistic.MAX.value],
        value = measures[Statistic.VALUE.value],
        other = (measures - VALUE_STATISTICS).takeIf { it.isNotEmpty() }
    )

    private fun microsToDuration(value: BigDecimal): Duration =
        Duration.ofNanos((value.toDouble() * NANOS_PER_MICRO).roundToLong())

    companion object {

        /**
         * Tag containing the type of the meter.
         */
        const val TYPE_TAG = "metric_type"

        private const val NANOS_PER_MICRO = 1_000.0

        private val TIMER_STATISTICS =
            setOf(Statistic.COUNT, Statistic.TOTAL_TIME, Statistic.MEAN, Statistic.MAX).map { it.value }.toSet()

        private val VALUE_STATISTICS =
            setOf(Statistic.COUNT, Statistic.TOTAL, Statistic.MEAN, Statistic.MAX, Statistic.VALUE).map { it.value }.toSet()
    }
}
