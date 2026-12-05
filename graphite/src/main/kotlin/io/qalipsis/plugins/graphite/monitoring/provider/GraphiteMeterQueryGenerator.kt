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

import io.qalipsis.api.meters.Statistic
import io.qalipsis.api.query.QueryAggregationOperator
import io.qalipsis.api.query.QueryClause
import io.qalipsis.api.report.DataField
import io.qalipsis.api.report.DataFieldType

/**
 * Query generator for the meters stored in Graphite, where each measurement of a meter snapshot is a distinct
 * series, identified by the tag `measurement` (and `percentile` for the percentiles).
 *
 * As for the other data providers, the meters are not aggregated: their points are returned as they were
 * published, since they are already aggregated on the period of the snapshots.
 *
 * @author Eric Jessé
 */
internal class GraphiteMeterQueryGenerator(prefix: String) :
    AbstractGraphiteQueryGenerator(GraphiteDataType.METER, prefix) {

    override val fields = FIELDS

    override fun isValidFieldName(fieldName: String) =
        fieldName in MEASUREMENTS_BY_FIELD.keys || percentileOf(fieldName) != null

    override fun isNumericFieldName(fieldName: String?) = fieldName != null && isValidFieldName(fieldName)

    override fun fieldExpressions(fieldName: String?): List<String> {
        requireNotNull(fieldName) { "A field is required to query the meters in Graphite, since each measurement is stored in its own series" }
        return percentileOf(fieldName)?.let { percentile ->
            listOf(
                GraphiteTagExpressions.isEqualTo(MEASUREMENT_TAG, Statistic.PERCENTILE.value),
                GraphiteTagExpressions.isEqualTo(PERCENTILE_TAG, percentile)
            )
        } ?: listOf(GraphiteTagExpressions.isIn(MEASUREMENT_TAG, MEASUREMENTS_BY_FIELD.getValue(fieldName)))
    }

    /**
     * All the measurements of the meters are retrieved, in order to rebuild complete records.
     */
    override fun retrievalFieldExpressions(fieldName: String?) = emptyList<String>()

    override fun translateValueFilter(clause: QueryClause): String = throw IllegalArgumentException(
        "The meters cannot be filtered on the field ${clause.name} with Graphite, since each measurement is stored in its own series"
    )

    override fun buildAggregationTargets(aggregation: QueryAggregationOperator, series: String) =
        mapOf(AggregationComponent.RAW to series)

    companion object {

        const val MEASUREMENT_TAG = "measurement"

        const val PERCENTILE_TAG = "percentile"

        const val TYPE_TAG = "type"

        const val PERCENTILE_FIELD_PREFIX = "percentile_"

        /**
         * Measurements stored in the series for each field of the meters.
         */
        val MEASUREMENTS_BY_FIELD = mapOf(
            "count" to listOf(Statistic.COUNT.value),
            "value" to listOf(Statistic.VALUE.value),
            "sum" to listOf(Statistic.TOTAL.value, Statistic.TOTAL_TIME.value),
            "mean" to listOf(Statistic.MEAN.value),
            "max" to listOf(Statistic.MAX.value)
        )

        /**
         * Field for each measurement stored in the series, the percentiles excepted.
         */
        val FIELDS_BY_MEASUREMENT = MEASUREMENTS_BY_FIELD.flatMap { (field, measurements) ->
            measurements.map { it to field }
        }.toMap()

        val FIELDS = MEASUREMENTS_BY_FIELD.keys.sorted().map { DataField(it, DataFieldType.NUMBER) }

        /**
         * Returns the observation point of the percentile field, or null if the field is not a percentile.
         */
        fun percentileOf(fieldName: String): String? =
            fieldName.takeIf { it.startsWith(PERCENTILE_FIELD_PREFIX) }
                ?.substringAfter(PERCENTILE_FIELD_PREFIX)
                ?.takeIf { it.toDoubleOrNull() != null }

        fun percentileField(observationPoint: String) = "$PERCENTILE_FIELD_PREFIX$observationPoint"
    }
}
