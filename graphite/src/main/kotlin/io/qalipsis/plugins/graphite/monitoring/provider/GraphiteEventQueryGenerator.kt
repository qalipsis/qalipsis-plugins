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

import io.qalipsis.api.query.QueryAggregationOperator
import io.qalipsis.api.query.QueryClause
import io.qalipsis.api.report.DataField
import io.qalipsis.api.report.DataFieldType
import io.qalipsis.plugins.graphite.monitoring.provider.GraphitePreparedQuery.Companion.TIMEFRAME_PLACEHOLDER
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteTagExpressions.CAMPAIGN_TAG

/**
 * Query generator for the events stored in Graphite, where the only stored field is the numeric value of the
 * events (0 for the events without numeric value).
 *
 * The aggregations that can be composed from per-bucket partial results (count, sum, min, max, average and
 * standard deviation) are computed by Graphite with `summarize` then `groupByTags` on the campaign; the
 * percentiles, which Graphite cannot aggregate over time and series at once, are computed by the client from the
 * raw points.
 *
 * @author Eric Jessé
 */
internal class GraphiteEventQueryGenerator(prefix: String) :
    AbstractGraphiteQueryGenerator(GraphiteDataType.EVENT, prefix) {

    override val fields = FIELDS

    override fun isValidFieldName(fieldName: String) = fieldName == NUMBER_FIELD

    override fun isNumericFieldName(fieldName: String?) = fieldName == NUMBER_FIELD

    override fun fieldExpressions(fieldName: String?) = emptyList<String>()

    override fun retrievalFieldExpressions(fieldName: String?) = emptyList<String>()

    override fun translateValueFilter(clause: QueryClause) = translateNumericComparison(clause)

    override fun buildAggregationTargets(
        aggregation: QueryAggregationOperator,
        series: String
    ): Map<AggregationComponent, String> {
        val zeroXFilesFactorSeries = withZeroXFilesFactor(series)
        val components = when (aggregation) {
            QueryAggregationOperator.COUNT -> listOf(AggregationComponent.COUNT)
            QueryAggregationOperator.SUM -> listOf(AggregationComponent.SUM)
            QueryAggregationOperator.MIN -> listOf(AggregationComponent.MIN)
            QueryAggregationOperator.MAX -> listOf(AggregationComponent.MAX)
            QueryAggregationOperator.AVERAGE -> listOf(AggregationComponent.SUM, AggregationComponent.COUNT)
            QueryAggregationOperator.STANDARD_DEVIATION -> listOf(
                AggregationComponent.SUM, AggregationComponent.COUNT, AggregationComponent.SUM_OF_SQUARES
            )

            QueryAggregationOperator.PERCENTILE_75,
            QueryAggregationOperator.PERCENTILE_99,
            QueryAggregationOperator.PERCENTILE_99_9 -> listOf(AggregationComponent.RAW)
        }
        return components.associateWith { component -> buildComponentTarget(component, zeroXFilesFactorSeries) }
    }

    private fun buildComponentTarget(component: AggregationComponent, series: String) = when (component) {
        AggregationComponent.COUNT -> summarizeByCampaign(series, "count", "sum")
        AggregationComponent.SUM -> summarizeByCampaign(series, "sum", "sum")
        AggregationComponent.MIN -> summarizeByCampaign(series, "min", "min")
        AggregationComponent.MAX -> summarizeByCampaign(series, "max", "max")
        AggregationComponent.SUM_OF_SQUARES -> summarizeByCampaign("pow($series,$SQUARE)", "sum", "sum")
        AggregationComponent.RAW -> series
    }

    /**
     * Aggregates the points of each series in time-buckets aligned on the epoch, then merges the buckets of all
     * the series of each campaign.
     */
    private fun summarizeByCampaign(series: String, bucketFunction: String, mergeFunction: String) =
        "groupByTags(${withZeroXFilesFactor("summarize($series,'$TIMEFRAME_PLACEHOLDER','$bucketFunction',false)")},'$mergeFunction','$CAMPAIGN_TAG')"

    /**
     * Keeps the buckets having at least one point, whatever the configured xFilesFactor.
     */
    private fun withZeroXFilesFactor(series: String) = "setXFilesFactor($series,0)"

    companion object {

        const val NUMBER_FIELD = "number"

        private const val SQUARE = 2

        val FIELDS = listOf(DataField(NUMBER_FIELD, DataFieldType.NUMBER))
    }
}
