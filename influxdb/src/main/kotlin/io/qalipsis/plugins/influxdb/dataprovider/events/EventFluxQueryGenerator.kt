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

import io.qalipsis.api.query.QueryAggregationOperator
import io.qalipsis.api.query.QueryDescription
import io.qalipsis.api.report.DataField
import io.qalipsis.api.report.DataFieldType
import io.qalipsis.plugins.influxdb.dataprovider.AbstractFluxQueryGenerator
import io.qalipsis.plugins.influxdb.dataprovider.ColumnKind
import io.qalipsis.plugins.influxdb.dataprovider.DataType
import io.qalipsis.plugins.influxdb.dataprovider.FluxLiterals
import io.qalipsis.plugins.influxdb.dataprovider.FluxPlaceholders
import io.qalipsis.plugins.influxdb.dataprovider.MeasurementNameCodec
import java.util.concurrent.TimeUnit

/**
 * Generator of the Flux queries on the events written by [io.qalipsis.plugins.influxdb.events.InfluxDbEventsPublisher]:
 * one measurement per event name, the tags of the event (including `tenant`, `campaign` and `scenario`)
 * plus the `level` as tags, and one field per type of value.
 *
 * The events are aggregated in time buckets of the requested timeframe, for each campaign.
 *
 * @author Eric Jessé
 */
internal class EventFluxQueryGenerator : AbstractFluxQueryGenerator(DataType.EVENT, MeasurementNameCodec()) {

    override val queryFields: List<DataField> = FIELDS

    override fun fieldKind(name: String): ColumnKind? = FIELD_KINDS[name]

    /**
     * The field `number` can be stored as integer, float or string (for the non-finite values), depending on the
     * original value: it is converted to a string, so that records of different series can be merged.
     */
    override val recordsNormalization: String =
        """|> map(fn: (r) => ({r with $NUMBER_FIELD: if exists r["$NUMBER_FIELD"] then string(v: r["$NUMBER_FIELD"]) else ""}))"""

    override fun buildAggregationQuery(
        source: String,
        query: QueryDescription,
        fieldPredicates: List<String>
    ): String {
        val values = selectValues(query.fieldName, fieldPredicates, listOf(CAMPAIGN_COLUMN)) { fieldColumn ->
            if (fieldColumn == null || query.aggregationOperation == QueryAggregationOperator.COUNT) {
                COUNTED_VALUE
            } else {
                "float(v: $fieldColumn)"
            }
        }
        val function = aggregationFunction(query.aggregationOperation)
        return listOf(
            source,
            values,
            """|> group(columns: ["$CAMPAIGN_COLUMN"])""",
            """|> aggregateWindow(every: ${FluxPlaceholders.EVERY}, fn: $function, createEmpty: false, timeSrc: "_start")""",
            """|> keep(columns: ["_time", "$CAMPAIGN_COLUMN", "_value"])""",
            "|> group()",
            """|> sort(columns: ["$CAMPAIGN_COLUMN", "_time"])"""
        ).joinToString("\n  ")
    }

    private fun aggregationFunction(operator: QueryAggregationOperator): String = when (operator) {
        QueryAggregationOperator.AVERAGE -> "mean"
        QueryAggregationOperator.MAX -> "max"
        QueryAggregationOperator.MIN -> "min"
        QueryAggregationOperator.SUM -> "sum"
        QueryAggregationOperator.STANDARD_DEVIATION -> "stddev"
        QueryAggregationOperator.COUNT -> "count"
        QueryAggregationOperator.PERCENTILE_99_9 -> quantile(QUANTILE_99_9)
        QueryAggregationOperator.PERCENTILE_99 -> quantile(QUANTILE_99)
        QueryAggregationOperator.PERCENTILE_75 -> quantile(QUANTILE_75)
    }

    /**
     * T-Digest estimation of the quantile, accurate for the extreme quantiles and bounded in memory.
     */
    private fun quantile(quantile: String) =
        """(column, tables=<-) => tables |> quantile(q: $quantile, method: "estimate_tdigest", column: column)"""

    companion object {

        const val NUMBER_FIELD = "number"

        /**
         * Value counted for each record when counting.
         */
        private val COUNTED_VALUE = FluxLiterals.float("1")

        private const val QUANTILE_99_9 = "0.999"

        private const val QUANTILE_99 = "0.99"

        private const val QUANTILE_75 = "0.75"

        /**
         * Fields written by the events publisher, by kind.
         */
        private val FIELD_KINDS = mapOf(
            "message" to ColumnKind.STRING_FIELD,
            "error" to ColumnKind.STRING_FIELD,
            "date" to ColumnKind.STRING_FIELD,
            "range" to ColumnKind.STRING_FIELD,
            "other" to ColumnKind.STRING_FIELD,
            "boolean" to ColumnKind.BOOLEAN_FIELD,
            NUMBER_FIELD to ColumnKind.NUMBER_FIELD,
            "duration_nanos" to ColumnKind.NUMBER_FIELD,
            "latitude" to ColumnKind.NUMBER_FIELD,
            "longitude" to ColumnKind.NUMBER_FIELD
        )

        /**
         * Returns true when [name] is a field written by the events publisher.
         */
        fun isEventField(name: String) = name in FIELD_KINDS

        /**
         * List of fields that can be used for aggregation and filters.
         */
        val FIELDS = listOf(
            DataField("message", DataFieldType.STRING),
            DataField("error", DataFieldType.STRING),
            DataField("date", DataFieldType.DATE),
            DataField("range", DataFieldType.STRING),
            DataField("other", DataFieldType.STRING),
            DataField("boolean", DataFieldType.BOOLEAN),
            DataField(NUMBER_FIELD, DataFieldType.NUMBER),
            DataField("duration_nanos", DataFieldType.NUMBER, TimeUnit.NANOSECONDS.toString()),
            DataField("latitude", DataFieldType.NUMBER),
            DataField("longitude", DataFieldType.NUMBER)
        ).sortedBy { it.name }
    }
}
