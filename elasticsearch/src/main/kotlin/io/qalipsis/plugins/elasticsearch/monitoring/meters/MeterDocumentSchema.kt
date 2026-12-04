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
import java.util.concurrent.TimeUnit

/**
 * Schema of the meters documents, as written by [ElasticsearchMeasurementPublisher]: each statistic of a snapshot
 * is stored in the nested array `metrics` under its lowercase name, the percentiles under
 * `percentile_<observation point>` (for example `percentile_99_9`).
 *
 * @author Eric Jessé
 */
internal object MeterDocumentSchema : DocumentSchema(
    dataType = ElasticsearchDataType.METERS,
    fields = Statistic.values().filterNot { it == Statistic.PERCENTILE }.map { metricField(it.value) }
) {

    const val PERCENTILE_PREFIX = "percentile_"

    const val TIMER_TYPE = "timer"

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
     * Returns true when the statistic [name] of a timer is a duration.
     */
    fun isTimerDuration(name: String) = name in TIMER_DURATION_STATISTICS || isPercentile(name)
}

private fun metricField(name: String) = DocumentField(name, DocumentFields.METRICS_PREFIX + name, FieldKind.NUMBER)
