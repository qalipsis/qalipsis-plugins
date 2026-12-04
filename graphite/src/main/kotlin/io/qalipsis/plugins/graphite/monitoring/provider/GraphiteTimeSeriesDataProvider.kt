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

import io.micronaut.context.annotation.Requirements
import io.micronaut.context.annotation.Requires
import io.qalipsis.api.Executors
import io.qalipsis.api.logging.LoggerHelper.logger
import io.qalipsis.api.query.AggregationQueryExecutionContext
import io.qalipsis.api.query.DataRetrievalQueryExecutionContext
import io.qalipsis.api.query.Page
import io.qalipsis.api.report.TimeSeriesDataProvider
import io.qalipsis.api.report.TimeSeriesMeter
import io.qalipsis.api.report.TimeSeriesRecord
import io.qalipsis.api.report.TimeSeriesValues
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteTagExpressions.CAMPAIGN_TAG
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteTagExpressions.SCENARIO_TAG
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteTagExpressions.SCOPE_TAG
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteTagExpressions.TENANT_TAG
import jakarta.annotation.Nullable
import jakarta.inject.Named
import jakarta.inject.Singleton
import java.time.Duration
import java.time.Instant
import kotlin.math.ceil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout

/**
 * Implementation of [TimeSeriesDataProvider] executing the queries prepared by [GraphiteEventDataProvider] and
 * [GraphiteMeterDataProvider] against the HTTP API of Graphite, for both events and meters.
 *
 * The queries are executed concurrently, each one within the configured timeout; a failing query is logged and
 * left out of the result, without affecting the others.
 *
 * @author Eric Jessé
 */
@Singleton
@Requirements(
    Requires(env = ["standalone", "head"]),
    Requires(bean = AbstractGraphiteDataProvider::class)
)
internal class GraphiteTimeSeriesDataProvider(
    @Nullable @Named(GraphiteDataProviderFactory.EVENTS_CLIENT) private val eventsClient: GraphiteHttpApiClient?,
    @Nullable @Named(GraphiteDataProviderFactory.METERS_CLIENT) private val metersClient: GraphiteHttpApiClient?,
    @Nullable private val eventsConfiguration: GraphiteEventDataProviderConfiguration?,
    @Nullable private val metersConfiguration: GraphiteMeterDataProviderConfiguration?,
    @Named(Executors.IO_EXECUTOR_NAME) private val ioCoroutineScope: CoroutineScope
) : TimeSeriesDataProvider {

    override suspend fun executeAggregations(
        preparedQueries: Map<String, String>,
        context: AggregationQueryExecutionContext
    ): Map<String, TimeSeriesValues> = executeConcurrently(preparedQueries) { query, source ->
        val scope = with(context) {
            GraphiteExecutionScope(
                tenant, campaignsReferences, scenariosNames, zones, query.dataType, from, until, aggregationTimeframe
            )
        }
        aggregate(query, source, scope)
    }

    private suspend fun aggregate(
        query: GraphitePreparedQuery,
        source: GraphiteSource,
        scope: GraphiteExecutionScope
    ): TimeSeriesValues {
        val components = coroutineScope {
            query.aggregationTargets.map { (component, target) ->
                async { component to source.client.render(scope.complete(target), scope.renderFrom, scope.end) }
            }.awaitAll().toMap()
        }
        return when (query.dataType) {
            GraphiteDataType.EVENT -> GraphiteAggregationCalculator.aggregateEvents(query.aggregation, components, scope)
            GraphiteDataType.METER -> GraphiteAggregationCalculator.aggregateMeters(
                components[AggregationComponent.RAW].orEmpty(), scope
            )
        }
    }

    /**
     * Retrieves the records matching the prepared queries. Graphite can neither count nor page the points:
     * all the points of the time range are fetched, then counted, sorted and paged by the client.
     */
    override suspend fun retrieveRecords(
        preparedQueries: Map<String, String>,
        context: DataRetrievalQueryExecutionContext
    ): Map<String, Page<TimeSeriesRecord>> = executeConcurrently(preparedQueries) { query, source ->
        val scope = with(context) {
            GraphiteExecutionScope(
                tenant, campaignsReferences, scenariosNames, zones, query.dataType, from, until, aggregationTimeframe
            )
        }
        val series = source.client.render(scope.complete(query.retrievalTarget), scope.renderFrom, scope.end)
        val records = when (query.dataType) {
            GraphiteDataType.EVENT -> source.converter.convertEvents(series, scope)
            GraphiteDataType.METER -> source.converter.convertMeters(series, scope.resolver, query.fieldName) { it in scope }
        }
        paginate(records, context.page, context.size, context.sort)
    }

    override suspend fun retrieveCampaignMeters(
        tenant: String,
        campaignKeys: Collection<String>,
        scenarioNames: Collection<String>
    ): List<TimeSeriesMeter> {
        val configuration = metersConfiguration ?: return emptyList()
        val client = metersClient ?: return emptyList()
        if (campaignKeys.isEmpty()) return emptyList()

        val expressions = GraphiteMeterQueryGenerator(configuration.prefix).scopeExpressions() + listOfNotNull(
            GraphiteTagExpressions.isEqualTo(TENANT_TAG, tenant),
            GraphiteTagExpressions.isIn(CAMPAIGN_TAG, campaignKeys),
            GraphiteTagExpressions.isEqualTo(SCOPE_TAG, CAMPAIGN_SCOPE),
            scenarioNames.takeIf { it.isNotEmpty() }?.let { GraphiteTagExpressions.isIn(SCENARIO_TAG, it) }
        )
        val until = Instant.now()
        val series = withTimeout(configuration.queryTimeout.toMillis()) {
            client.render(GraphiteTagExpressions.seriesByTag(expressions), until - configuration.campaignMetersLookback, until)
        }
        return GraphiteRecordConverter(configuration.prefix)
            .convertMeters(series, TagValuesResolver(campaignKeys, scenarioNames))
            .sortedWith(compareBy<TimeSeriesMeter>({ it.name }, { it.timestamp }))
    }

    /**
     * Graphite does not provide the storage used by a set of series: 0 is returned.
     */
    override suspend fun retrieveUsedStorage(tenant: String): Long = 0L

    /**
     * Executes the queries concurrently on the IO dispatcher, as children of a supervisor scope of the caller:
     * a failing query neither cancels the others nor the IO scope of QALIPSIS (which does not supervise its jobs
     * in all the versions), and the queries are cancelled with the caller.
     */
    private suspend fun <T> executeConcurrently(
        preparedQueries: Map<String, String>,
        execution: suspend (GraphitePreparedQuery, GraphiteSource) -> T
    ): Map<String, T> = supervisorScope {
        val ioContext = ioCoroutineScope.coroutineContext.minusKey(Job)
        val jobs = preparedQueries.mapValues { (key, serializedQuery) ->
            async(ioContext) {
                val query = GraphitePreparedQuery.deserialize(serializedQuery)
                val source = source(query.dataType)
                withTimeout(source.timeout.toMillis()) {
                    log.debug { "Executing the Graphite query $key" }
                    execution(query, source)
                }
            }
        }
        jobs.mapNotNull { (key, job) ->
            try {
                key to job.await()
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                log.error(e) { "The Graphite query $key could not be executed: ${e.message}" }
                null
            }
        }.toMap()
    }

    private fun source(dataType: GraphiteDataType) = when (dataType) {
        GraphiteDataType.EVENT -> GraphiteSource(
            requireNotNull(eventsClient) { "The Graphite events provider was not enabled" },
            requireNotNull(eventsConfiguration) { "The Graphite events provider was not enabled" }
        )

        GraphiteDataType.METER -> GraphiteSource(
            requireNotNull(metersClient) { "The Graphite meters provider was not enabled" },
            requireNotNull(metersConfiguration) { "The Graphite meters provider was not enabled" }
        )
    }

    /**
     * Client and settings to query a type of data.
     */
    private class GraphiteSource(val client: GraphiteHttpApiClient, configuration: GraphiteDataProviderConfiguration) {

        val timeout: Duration = configuration.queryTimeout

        val converter = GraphiteRecordConverter(configuration.prefix)
    }

    companion object {

        private const val CAMPAIGN_SCOPE = "campaign"

        private const val ASCENDING_ORDER = "asc"

        private val log = logger()

        /**
         * Sorts the records by timestamp, descending by default, and extracts the requested page.
         */
        fun paginate(records: List<TimeSeriesRecord>, page: Int, size: Int, sort: String?): Page<TimeSeriesRecord> {
            val sorted = if (sort.equals(ASCENDING_ORDER, ignoreCase = true)) {
                records.sortedBy { it.timestamp }
            } else {
                records.sortedByDescending { it.timestamp }
            }
            return Page(
                page = page,
                totalPages = ceil(records.size.toDouble() / size).toInt(),
                totalElements = records.size.toLong(),
                elements = sorted.drop(page * size).take(size)
            )
        }
    }
}
