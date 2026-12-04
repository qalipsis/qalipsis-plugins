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

package io.qalipsis.plugins.elasticsearch.monitoring.dataprovider

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import io.qalipsis.api.report.TimeSeriesAggregationResult
import io.qalipsis.api.report.TimeSeriesValues
import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.QueryDsl.toBigDecimalOrNull
import java.math.BigDecimal
import java.time.Instant
import kotlin.math.sqrt

/**
 * Executor of the aggregation of events in time-buckets, per campaign.
 *
 * @author Eric Jessé
 */
internal class EventAggregationExecutor(
    private val client: ElasticsearchDataClient,
    private val preparedQuery: ElasticsearchPreparedQuery,
    private val scope: ExecutionScope
) : QueryExecutor<TimeSeriesValues> {

    override suspend fun execute(): TimeSeriesValues {
        val response = client.search(buildRequest(client.supportsFixedInterval()))
        val elapsedTimeCalculator = ElapsedTimeCalculator()
        val values = response.path("aggregations").path(CAMPAIGNS).path("buckets").flatMap { campaignBucket ->
            val campaign = scope.originalCampaignKey(campaignBucket.path("key").asText())
            campaignBucket.path(BUCKETS).path("buckets").map { bucket ->
                val start = Instant.ofEpochMilli(bucket.path("key").asLong())
                TimeSeriesAggregationResult(
                    start = start,
                    elapsed = elapsedTimeCalculator.elapsed("$campaign", start),
                    campaign = campaign,
                    value = readValue(bucket)
                )
            }
        }
        return TimeSeriesValues(values = values, summary = null)
    }

    /**
     * Builds the search request with the aggregations per campaign, then per time-bucket.
     */
    private fun buildRequest(fixedIntervalSupported: Boolean): ObjectNode {
        val histogram = QueryDsl.objectNode().apply {
            putObject("date_histogram")
                .put("field", DocumentFields.TIMESTAMP)
                .put(if (fixedIntervalSupported) "fixed_interval" else "interval", "${scope.timeframe.toMillis()}ms")
                .put("min_doc_count", 1)
            preparedQuery.metric?.let { putObject("aggs").set<JsonNode>(METRIC, it) }
        }
        val campaigns = QueryDsl.termsAggregation(DocumentFields.CAMPAIGN, scope.campaigns.size.coerceAtLeast(1))
        campaigns.putObject("aggs").set<JsonNode>(BUCKETS, histogram)
        return QueryDsl.objectNode().apply {
            put("size", 0)
            set<JsonNode>("query", ExecutionQueryBuilder.build(preparedQuery, scope))
            putObject("aggs").set<JsonNode>(CAMPAIGNS, campaigns)
        }
    }

    /**
     * Reads the value of a time-bucket, from the result of the metric aggregation or the count of documents.
     */
    private fun readValue(bucket: JsonNode): BigDecimal? {
        if (preparedQuery.metric == null) {
            return BigDecimal.valueOf(bucket.path("doc_count").asLong())
        }
        val metric = bucket.path(METRIC)
        return when {
            metric.has(VARIANCE) -> sampleStandardDeviation(metric)
            metric.has(PERCENTILES) -> metric.path(PERCENTILES).elements().asSequence().firstOrNull().toBigDecimalOrNull()
            else -> metric.path("value").toBigDecimalOrNull()
        }
    }

    /**
     * Computes the sample standard deviation from the population variance of the `extended_stats`, like the other
     * data providers (SQL `STDDEV`): it is undefined for less than two values.
     */
    private fun sampleStandardDeviation(stats: JsonNode): BigDecimal? {
        val count = stats.path(COUNT).asLong()
        val populationVariance = stats.path(VARIANCE).toBigDecimalOrNull()
        return populationVariance?.takeIf { count > 1 }
            ?.let { sqrt(it.toDouble() * count / (count - 1)) }
            ?.takeIf(Double::isFinite)
            ?.let(BigDecimal::valueOf)
    }

    private companion object {

        const val CAMPAIGNS = "campaigns"

        const val BUCKETS = "buckets"

        const val METRIC = "metric"

        const val VARIANCE = "variance"

        const val COUNT = "count"

        const val PERCENTILES = "values"
    }
}
