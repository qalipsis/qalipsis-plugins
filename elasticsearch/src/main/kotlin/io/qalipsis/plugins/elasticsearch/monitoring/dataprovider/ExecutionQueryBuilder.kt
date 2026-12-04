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
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Context of the execution of a prepared query, common to the aggregations and the retrieval of records.
 */
internal data class ExecutionScope(
    val tenant: String,
    val campaigns: Set<String>,
    val scenarios: Set<String>,
    val zones: Set<String>,
    val from: Instant,
    val until: Instant,
    val timeframe: Duration
) {

    private val campaignsByLowercaseKey = campaigns.associateBy(String::lowercase)

    /**
     * Returns the campaign key as provided in the context, since the index templates store the tags in lowercase.
     */
    fun originalCampaignKey(storedKey: String?): String? =
        storedKey?.let { campaignsByLowercaseKey[it.lowercase()] ?: it }
}

/**
 * Builder of the complete query to execute, adding the execution context to the [ElasticsearchPreparedQuery].
 *
 * @author Eric Jessé
 */
internal object ExecutionQueryBuilder {

    private val METER_SCOPES = listOf(DocumentFields.PERIOD_SCOPE, DocumentFields.CAMPAIGN_SCOPE)

    private val SECONDS_ROUNDING_LIMIT = Duration.ofSeconds(10)

    private val MINUTES_ROUNDING_LIMIT = Duration.ofMinutes(10)

    /**
     * Builds the boolean query restricting the [preparedQuery] to the tenant, campaigns, scenarios, zones
     * and rounded time range of the [scope].
     *
     * As in the other data providers, the meters without scenario (resp. zone) are selected when no scenario
     * (resp. zone) is specified, and only the meters scoped to a period or to the whole campaign are considered.
     */
    fun build(preparedQuery: ElasticsearchPreparedQuery, scope: ExecutionScope): ObjectNode {
        val (start, end) = roundStartAndEnd(scope.timeframe, scope.from, scope.until)
        val isMeter = preparedQuery.dataType == ElasticsearchDataType.METERS
        val filters = mutableListOf<JsonNode>(
            preparedQuery.filter,
            QueryDsl.term(DocumentFields.TENANT, scope.tenant),
            QueryDsl.terms(DocumentFields.CAMPAIGN, scope.campaigns),
            QueryDsl.timeRange(DocumentFields.TIMESTAMP, start, end)
        )
        val mustNot = mutableListOf<JsonNode>()
        restrict(DocumentFields.SCENARIO, scope.scenarios, isMeter, filters, mustNot)
        restrict(DocumentFields.ZONE, scope.zones, isMeter, filters, mustNot)
        if (isMeter) {
            filters.add(QueryDsl.terms(DocumentFields.SCOPE, METER_SCOPES))
        }
        return QueryDsl.bool(filter = filters, mustNot = mustNot)
    }

    private fun restrict(
        field: String,
        values: Set<String>,
        requireAbsenceWhenEmpty: Boolean,
        filters: MutableList<JsonNode>,
        mustNot: MutableList<JsonNode>
    ) {
        when {
            values.isNotEmpty() -> filters.add(QueryDsl.terms(field, values))
            requireAbsenceWhenEmpty -> mustNot.add(QueryDsl.exists(field))
        }
    }

    /**
     * Rounds the boundaries of the time range according to the timeframe, so that the buckets remain stable
     * between consecutive calls.
     */
    fun roundStartAndEnd(timeframe: Duration, start: Instant, end: Instant): Pair<Instant, Instant> {
        val unit = when {
            timeframe <= SECONDS_ROUNDING_LIMIT -> ChronoUnit.SECONDS
            timeframe <= MINUTES_ROUNDING_LIMIT -> ChronoUnit.MINUTES
            else -> ChronoUnit.HOURS
        }
        return start.truncatedTo(unit) to end.truncatedTo(unit).plus(1, unit)
    }
}
