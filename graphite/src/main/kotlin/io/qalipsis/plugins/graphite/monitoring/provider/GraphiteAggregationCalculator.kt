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
import io.qalipsis.api.report.TimeSeriesAggregationResult
import io.qalipsis.api.report.TimeSeriesValues
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteTagExpressions.CAMPAIGN_TAG
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Converter of the series rendered by Graphite into [TimeSeriesValues], completing the aggregations that Graphite
 * cannot compute on its own (average, standard deviation, percentiles).
 *
 * @author Eric Jessé
 */
internal object GraphiteAggregationCalculator {

    private const val PERCENTILE_75 = 0.75

    private const val PERCENTILE_99 = 0.99

    private const val PERCENTILE_99_9 = 0.999

    /**
     * Computes the aggregation of the events in each time-bucket of each campaign, from the rendered [components].
     */
    fun aggregateEvents(
        aggregation: QueryAggregationOperator,
        components: Map<AggregationComponent, List<GraphiteRenderedSeries>>,
        scope: GraphiteExecutionScope
    ): TimeSeriesValues {
        val values = if (AggregationComponent.RAW in components) {
            bucketRawValues(components.getValue(AggregationComponent.RAW), scope)
                .mapValues { (_, values) -> percentile(values, percentileRatio(aggregation)) }
        } else {
            combineComponents(aggregation, components.mapValues { (_, series) -> indexByCampaignAndBucket(series) })
        }
        val buckets = values.map { (key, value) -> BucketValue(scope.resolver.campaign(key.first), null, key.second, value) }
        return TimeSeriesValues(values = toResults(buckets).map { it.second })
    }

    /**
     * Converts the points of the meters into results, the points with the scope `campaign` being the summary.
     */
    fun aggregateMeters(series: List<GraphiteRenderedSeries>, scope: GraphiteExecutionScope): TimeSeriesValues {
        val buckets = series.flatMap { renderedSeries ->
            val scopeTag = CAMPAIGN_SCOPE.takeIf { GraphiteExecutionScope.isCampaignScope(renderedSeries.tags) }
            val campaign = scope.resolver.campaign(renderedSeries.tags[CAMPAIGN_TAG])
            renderedSeries.points().filter { (timestamp, _) -> timestamp in scope }
                .map { (timestamp, value) -> BucketValue(campaign, scopeTag, timestamp, BigDecimal.valueOf(value)) }
        }
        val results = toResults(buckets)
        return TimeSeriesValues(
            values = results.filter { it.first == null }.map { it.second },
            summary = results.firstOrNull { it.first == CAMPAIGN_SCOPE }?.second
        )
    }

    /**
     * Builds the [TimeSeriesAggregationResult]s sorted by campaign and bucket, the elapsed time being computed per
     * campaign and scope from the first bucket of each.
     *
     * @return pairs of scope and result
     */
    private fun toResults(buckets: List<BucketValue>): List<Pair<String?, TimeSeriesAggregationResult>> {
        val firstBuckets = mutableMapOf<Pair<String?, String?>, Instant>()
        return buckets.sortedWith(BUCKETS_ORDER).map { bucket ->
            val firstBucket = firstBuckets.computeIfAbsent(bucket.campaign to bucket.scope) { bucket.start }
            bucket.scope to TimeSeriesAggregationResult(
                start = bucket.start,
                elapsed = Duration.between(firstBucket, bucket.start),
                campaign = bucket.campaign,
                value = bucket.value
            )
        }
    }

    private fun indexByCampaignAndBucket(series: List<GraphiteRenderedSeries>) = series.flatMap { renderedSeries ->
        renderedSeries.points().map { (bucket, value) -> (renderedSeries.tags[CAMPAIGN_TAG] to bucket) to value }
    }.toMap()

    private fun combineComponents(
        aggregation: QueryAggregationOperator,
        components: Map<AggregationComponent, Map<Pair<String?, Instant>, Double>>
    ): Map<Pair<String?, Instant>, BigDecimal?> {
        val sums = components[AggregationComponent.SUM].orEmpty()
        val counts = components[AggregationComponent.COUNT].orEmpty()
        val sumsOfSquares = components[AggregationComponent.SUM_OF_SQUARES].orEmpty()
        val keys = components.values.flatMap { it.keys }.toSet()
        return keys.associateWith { key ->
            when (aggregation) {
                QueryAggregationOperator.COUNT -> counts[key]
                QueryAggregationOperator.SUM -> sums[key]
                QueryAggregationOperator.MIN -> components[AggregationComponent.MIN]?.get(key)
                QueryAggregationOperator.MAX -> components[AggregationComponent.MAX]?.get(key)
                QueryAggregationOperator.AVERAGE -> average(sums[key], counts[key])
                QueryAggregationOperator.STANDARD_DEVIATION -> sampleStandardDeviation(sums[key], counts[key], sumsOfSquares[key])
                else -> null
            }?.let(BigDecimal::valueOf)
        }
    }

    private fun average(sum: Double?, count: Double?) =
        if (sum != null && count != null && count > 0) sum / count else null

    /**
     * Computes the sample standard deviation, as PostgreSQL `STDDEV` does: null for less than two values.
     */
    private fun sampleStandardDeviation(sum: Double?, count: Double?, sumOfSquares: Double?): Double? {
        if (sum == null || count == null || sumOfSquares == null || count < 2) return null
        val variance = (sumOfSquares - sum * sum / count) / (count - 1)
        return sqrt(variance.coerceAtLeast(0.0))
    }

    private fun bucketRawValues(series: List<GraphiteRenderedSeries>, scope: GraphiteExecutionScope) =
        series.flatMap { renderedSeries ->
            renderedSeries.points().filter { (timestamp, _) -> timestamp in scope }.map { (timestamp, value) ->
                (renderedSeries.tags[CAMPAIGN_TAG] to scope.bucketOf(timestamp)) to value
            }
        }.groupBy({ it.first }, { it.second })

    private fun percentileRatio(aggregation: QueryAggregationOperator) = when (aggregation) {
        QueryAggregationOperator.PERCENTILE_75 -> PERCENTILE_75
        QueryAggregationOperator.PERCENTILE_99 -> PERCENTILE_99
        QueryAggregationOperator.PERCENTILE_99_9 -> PERCENTILE_99_9
        else -> throw IllegalArgumentException("The aggregation $aggregation is not a percentile")
    }

    /**
     * Computes the percentile with a linear interpolation between the closest ranks.
     */
    fun percentile(values: List<Double>, ratio: Double): BigDecimal? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val rank = (sorted.size - 1) * ratio
        val lowerIndex = floor(rank).toInt()
        val upperIndex = (lowerIndex + 1).coerceAtMost(sorted.lastIndex)
        val result = sorted[lowerIndex] + (rank - lowerIndex) * (sorted[upperIndex] - sorted[lowerIndex])
        return BigDecimal.valueOf(result)
    }

    private const val CAMPAIGN_SCOPE = "campaign"

    private val BUCKETS_ORDER = compareBy<BucketValue>({ it.campaign }, { it.start })

    private data class BucketValue(val campaign: String?, val scope: String?, val start: Instant, val value: BigDecimal?)
}
