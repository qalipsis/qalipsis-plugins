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

package io.qalipsis.plugins.elasticsearch.monitoring.meters

import io.qalipsis.api.meters.Statistic
import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.DocumentField
import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.DocumentFields
import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.DocumentSchema
import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.ElasticsearchDataType
import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.FieldKind
import java.math.BigDecimal
import java.util.concurrent.TimeUnit

/**
 * Schema of the meters documents, as written by [ElasticsearchMeasurementPublisher]: each statistic of a snapshot
 * is stored in the nested array `metrics` under its lowercase name, the percentiles under
 * `percentile_<observation point>`, where the decimal separator of the observation point is replaced by an underscore
 * (for example `percentile_99_9` for 99.9 and `percentile_90_05` for 90.05).
 *
 * Before QALI-798, the publisher removed any `.0` from the observation point, so that the legacy key of a percentile
 * having a zero right after its decimal separator is ambiguous: 90.05 was stored as `percentile_905` and 9.05
 * as `percentile_95`. The keys of all the other percentiles did not change.
 *
 * @author Eric Jessé
 */
internal object MeterDocumentSchema : DocumentSchema(
    dataType = ElasticsearchDataType.METERS,
    fields = Statistic.values().filterNot { it == Statistic.PERCENTILE }.map { metricField(it.value) }
) {

    const val PERCENTILE_PREFIX = "percentile_"

    const val TIMER_TYPE = "timer"

    private const val DECIMAL_SEPARATOR = '.'

    private const val ENCODED_DECIMAL_SEPARATOR = '_'

    private val MAX_PERCENTAGE = BigDecimal(100)

    /**
     * Unit of the durations recorded by the timers of QALIPSIS.
     */
    val TIMER_UNIT = TimeUnit.MICROSECONDS

    private val PERCENTILE_FIELD_PATTERN = Regex("^${PERCENTILE_PREFIX}[0-9]+(_[0-9]+)?$")

    /**
     * Statistics of the timers, besides the percentiles, expressed in [TIMER_UNIT].
     */
    private val TIMER_DURATION_STATISTICS = setOf(Statistic.TOTAL_TIME.value, Statistic.MEAN.value, Statistic.MAX.value)

    override fun resolveField(name: String): DocumentField? =
        super.resolveField(name) ?: name.takeIf(::isPercentile)?.let(::metricField)

    fun isPercentile(name: String) = PERCENTILE_FIELD_PATTERN.matches(name)

    /**
     * Encodes the [observationPoint] of a distribution statistic for the name of its field, for example `90_05` for 90.05.
     */
    fun encodeObservationPoint(observationPoint: Double): String =
        BigDecimal.valueOf(observationPoint).stripTrailingZeros().toPlainString()
            .replace(DECIMAL_SEPARATOR, ENCODED_DECIMAL_SEPARATOR)

    /**
     * Decodes the percentage of the percentile field [name], for example `99.9` for `percentile_99_9`.
     * Returns null when the field is not a percentile, or when it is a legacy key that cannot be a percentage
     * (for example `percentile_905`, written for 90.05 before QALI-798).
     */
    fun percentage(name: String): Double? = name.takeIf(::isPercentile)
        ?.removePrefix(PERCENTILE_PREFIX)
        ?.replace(ENCODED_DECIMAL_SEPARATOR, DECIMAL_SEPARATOR)
        ?.toBigDecimal()
        ?.takeIf { it <= MAX_PERCENTAGE }
        ?.toDouble()

    /**
     * Returns true when the statistic [name] of a timer is a duration.
     */
    fun isTimerDuration(name: String) = name in TIMER_DURATION_STATISTICS || isPercentile(name)
}

private fun metricField(name: String) = DocumentField(name, DocumentFields.METRICS_PREFIX + name, FieldKind.NUMBER)
