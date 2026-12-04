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

import io.qalipsis.api.meters.Statistic
import io.qalipsis.api.query.QueryDescription
import io.qalipsis.api.report.DataField
import io.qalipsis.api.report.DataFieldType
import io.qalipsis.plugins.influxdb.dataprovider.AbstractFluxQueryGenerator
import io.qalipsis.plugins.influxdb.dataprovider.ColumnKind
import io.qalipsis.plugins.influxdb.dataprovider.DataType
import io.qalipsis.plugins.influxdb.dataprovider.FluxLiterals
import io.qalipsis.plugins.influxdb.dataprovider.MeasurementNameCodec

/**
 * Generator of the Flux queries on the meters written by
 * [io.qalipsis.plugins.influxdb.meters.InfluxdbMeasurementPublisher]: one measurement per meter name (prefixed),
 * the tags of the meter (including `tenant`, `campaign`, `scenario` and `scope`) plus the `metric_type` as tags,
 * and one field per statistic, the percentiles being named `percentile_<observation point>`.
 *
 * Like in the other implementations of the platform, the values of the meters are not aggregated but returned
 * as recorded, with their scope, so that the campaign-level value can be returned as a summary.
 *
 * @author Eric Jessé
 */
internal class MeterFluxQueryGenerator(
    measurementNameCodec: MeasurementNameCodec
) : AbstractFluxQueryGenerator(DataType.METER, measurementNameCodec) {

    override val queryFields: List<DataField> = FIELDS

    override fun fieldKind(name: String): ColumnKind? = ColumnKind.NUMBER_FIELD.takeIf { isMeterField(name) }

    /**
     * Only the periodic and campaign-level snapshots are considered.
     */
    override val mandatoryPredicates: List<String> =
        listOf(SCOPES.joinToString(" or ", "(", ")") { "${FluxLiterals.column(SCOPE_TAG)} == ${FluxLiterals.string(it)}" })

    override fun buildAggregationQuery(
        source: String,
        query: QueryDescription,
        fieldPredicates: List<String>
    ): String {
        val values = selectValues(query.fieldName, fieldPredicates, listOf(CAMPAIGN_COLUMN, SCOPE_TAG)) { fieldColumn ->
            fieldColumn?.let { "float(v: $it)" }
        }
        return listOf(source, values, "|> group()", """|> sort(columns: ["$CAMPAIGN_COLUMN", "_time"])""")
            .joinToString("\n  ")
    }

    companion object {

        const val SCOPE_TAG = "scope"

        const val CAMPAIGN_SCOPE = "campaign"

        const val PERIOD_SCOPE = "period"

        const val PERCENTILE_PREFIX = "percentile_"

        private val SCOPES = listOf(PERIOD_SCOPE, CAMPAIGN_SCOPE)

        /**
         * Fields written for the statistics of the meters, beside the percentiles.
         */
        val STATISTIC_FIELDS = Statistic.values().filterNot { it == Statistic.PERCENTILE }.map { it.value }.toSet()

        /**
         * Fields that can be used for aggregation and filters, when the actual ones cannot be discovered.
         */
        val FIELDS = STATISTIC_FIELDS.sorted().map { DataField(it, DataFieldType.NUMBER) }

        /**
         * Returns true when [name] is a field written by the meters publisher.
         */
        fun isMeterField(name: String) = name in STATISTIC_FIELDS || name.startsWith(PERCENTILE_PREFIX)
    }
}
