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
import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.QueryDsl.firstValue
import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.QueryDsl.toBigDecimalOrNull
import java.time.Instant

/**
 * Executor of the "aggregation" of meters: as in the other data providers, the meters are already aggregated
 * by the factories, so the values of the snapshots are returned as-is, sorted by campaign and timestamp.
 * The snapshots with `scope=campaign` provide the [TimeSeriesValues.summary], the others the [TimeSeriesValues.values].
 *
 * All the snapshots of the time range are returned, whatever their count.
 *
 * @author Eric Jessé
 */
internal class MeterAggregationExecutor(
    private val client: ElasticsearchDataClient,
    private val preparedQuery: ElasticsearchPreparedQuery,
    private val scope: ExecutionScope
) : QueryExecutor<TimeSeriesValues> {

    override suspend fun execute(): TimeSeriesValues {
        val hits = client.searchAll(buildRequest())
        val elapsedTimeCalculator = ElapsedTimeCalculator()
        val scopedResults = hits.map { hit ->
            val fields = hit.path("fields")
            val start = Instant.ofEpochMilli(fields.path(DocumentFields.TIMESTAMP).firstValue()!!.asLong())
            val campaign = scope.originalCampaignKey(fields.path(DocumentFields.CAMPAIGN).firstValue()?.asText())
            val meterScope = fields.path(DocumentFields.SCOPE).firstValue()?.asText()
            meterScope to TimeSeriesAggregationResult(
                start = start,
                elapsed = elapsedTimeCalculator.elapsed("$campaign:$meterScope", start),
                campaign = campaign,
                value = preparedQuery.fieldPath?.let { fields.path(it).firstValue().toBigDecimalOrNull() }
            )
        }
        return TimeSeriesValues(
            values = scopedResults.filter { it.first != DocumentFields.CAMPAIGN_SCOPE }.map { it.second },
            summary = scopedResults.firstOrNull { it.first == DocumentFields.CAMPAIGN_SCOPE }?.second
        )
    }

    /**
     * Builds the search request, reading the values from the doc values, so that it does not depend on the storage
     * of the source of the documents. No stored field is loaded (not even `_id`): with the compressed stored fields
     * of the indices, loading them is by far the most expensive part of the request.
     */
    private fun buildRequest(): ObjectNode = QueryDsl.objectNode().apply {
        put("_source", false)
        put("stored_fields", NO_STORED_FIELDS)
        set<JsonNode>("query", ExecutionQueryBuilder.build(preparedQuery, scope))
        putArray("sort")
            .add(QueryDsl.sort(DocumentFields.CAMPAIGN, ASCENDING, KEYWORD_TYPE))
            .add(QueryDsl.sort(DocumentFields.TIMESTAMP, ASCENDING, DATE_TYPE))
        putArray("docvalue_fields").apply {
            add(QueryDsl.epochMillisDocValue(DocumentFields.TIMESTAMP))
            add(DocumentFields.CAMPAIGN)
            add(DocumentFields.SCOPE)
            preparedQuery.fieldPath?.let(::add)
        }
    }

    private companion object {

        const val ASCENDING = "asc"

        const val KEYWORD_TYPE = "keyword"

        const val DATE_TYPE = "date"

        const val NO_STORED_FIELDS = "_none_"
    }
}
