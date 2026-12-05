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
import io.micronaut.context.annotation.Requirements
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Nullable
import io.qalipsis.api.Executors
import io.qalipsis.api.logging.LoggerHelper.logger
import io.qalipsis.api.query.AggregationQueryExecutionContext
import io.qalipsis.api.query.DataRetrievalQueryExecutionContext
import io.qalipsis.api.query.Page
import io.qalipsis.api.report.TimeSeriesDataProvider
import io.qalipsis.api.report.TimeSeriesMeter
import io.qalipsis.api.report.TimeSeriesRecord
import io.qalipsis.api.report.TimeSeriesValues
import jakarta.inject.Named
import jakarta.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Implementation of [TimeSeriesDataProvider] for the events and meters stored in Elasticsearch, executing
 * the queries prepared by [AbstractElasticsearchDataProvider].
 *
 * The data type carried by each prepared query selects the client to use, so that a Head can enable only
 * the events or the meters provider. The queries are executed concurrently, each one with a timeout:
 * a failing query is logged and missing from the result, without failing the others.
 *
 * @author Eric Jessé
 */
@Singleton
@Requirements(
    Requires(env = ["standalone", "head"]),
    Requires(beans = [AbstractElasticsearchDataProvider::class])
)
internal class ElasticsearchTimeSeriesDataProvider(
    @Nullable @Named(ElasticsearchDataClientFactory.EVENTS_DATA_CLIENT) private val eventsClient: ElasticsearchDataClient?,
    @Nullable @Named(ElasticsearchDataClientFactory.METERS_DATA_CLIENT) private val metersClient: ElasticsearchDataClient?,
    @Named(Executors.IO_EXECUTOR_NAME) private val ioDispatcher: CoroutineDispatcher
) : TimeSeriesDataProvider {

    override suspend fun executeAggregations(
        preparedQueries: Map<String, String>,
        context: AggregationQueryExecutionContext
    ): Map<String, TimeSeriesValues> {
        val scope = with(context) {
            ExecutionScope(tenant, campaignsReferences, scenariosNames, zones, from, until, aggregationTimeframe)
        }
        return executeConcurrently(preparedQueries) { query, client ->
            when (query.dataType) {
                ElasticsearchDataType.EVENTS -> EventAggregationExecutor(client, query, scope)
                ElasticsearchDataType.METERS -> MeterAggregationExecutor(client, query, scope)
            }
        }
    }

    override suspend fun retrieveRecords(
        preparedQueries: Map<String, String>,
        context: DataRetrievalQueryExecutionContext
    ): Map<String, Page<TimeSeriesRecord>> {
        val scope = with(context) {
            ExecutionScope(tenant, campaignsReferences, scenariosNames, zones, from, until, aggregationTimeframe)
        }
        return executeConcurrently(preparedQueries) { query, client ->
            val converter = when (query.dataType) {
                ElasticsearchDataType.EVENTS -> TimeSeriesEventRecordConverter
                ElasticsearchDataType.METERS -> TimeSeriesMeterRecordConverter
            }
            DataRetrievalExecutor(client, converter, query, scope, context.page, context.size, context.sort)
        }
    }

    override suspend fun retrieveCampaignMeters(
        tenant: String,
        campaignKeys: Collection<String>,
        scenarioNames: Collection<String>
    ): List<TimeSeriesMeter> {
        val client = metersClient ?: return emptyList()
        val filters = listOfNotNull(
            QueryDsl.term(DocumentFields.TENANT, tenant),
            QueryDsl.terms(DocumentFields.CAMPAIGN, campaignKeys),
            QueryDsl.term(DocumentFields.SCOPE, DocumentFields.CAMPAIGN_SCOPE),
            scenarioNames.takeIf { it.isNotEmpty() }?.let { QueryDsl.terms(DocumentFields.SCENARIO, it) }
        )
        val request = QueryDsl.objectNode().apply {
            put("size", client.maxRecords)
            set<JsonNode>("query", QueryDsl.bool(filter = filters))
            putArray("sort")
                .add(QueryDsl.sort(DocumentFields.NAME, ASCENDING, KEYWORD_TYPE))
                .add(QueryDsl.sort(DocumentFields.TIMESTAMP, ASCENDING, DATE_TYPE))
        }
        return withContext(ioDispatcher) {
            client.search(request).path("hits").path("hits")
                .map { TimeSeriesMeterRecordConverter.convert(it.path("_source")) }
        }
    }

    /**
     * Estimates the storage used by the tenant, as the share of its documents in the size of the indices.
     * This function never fails, but returns 0 when the storage cannot be estimated.
     */
    override suspend fun retrieveUsedStorage(tenant: String): Long =
        listOfNotNull(eventsClient, metersClient).sumOf { estimateUsedStorage(it, tenant) }

    private suspend fun estimateUsedStorage(client: ElasticsearchDataClient, tenant: String): Long = try {
        withContext(ioDispatcher) {
            val storeSize = async { client.primaryStoreSize() }
            val totalCount = async { client.count(QueryDsl.matchAll()) }
            val tenantCount = async { client.count(QueryDsl.term(DocumentFields.TENANT, tenant)) }
            val total = totalCount.await()
            if (total == 0L) 0L else (storeSize.await().toDouble() * tenantCount.await() / total).toLong()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.warn(e) { "The used storage of the tenant $tenant could not be estimated: ${e.message}" }
        0L
    }

    private suspend fun <T> executeConcurrently(
        preparedQueries: Map<String, String>,
        executorBuilder: (ElasticsearchPreparedQuery, ElasticsearchDataClient) -> QueryExecutor<T>
    ): Map<String, T> = withContext(ioDispatcher) {
        preparedQueries.map { (key, serializedQuery) ->
            key to async { executeSafely(key, serializedQuery, executorBuilder) }
        }.mapNotNull { (key, job) -> job.await()?.let { key to it } }.toMap()
    }

    /**
     * Executes a single query, returning null when it fails or exceeds the configured timeout.
     */
    private suspend fun <T> executeSafely(
        key: String,
        serializedQuery: String,
        executorBuilder: (ElasticsearchPreparedQuery, ElasticsearchDataClient) -> QueryExecutor<T>
    ): T? = try {
        val query = ElasticsearchPreparedQuery.deserialize(serializedQuery)
        val client = clientFor(query.dataType)
        withTimeout(client.queryTimeout.toMillis()) {
            executorBuilder(query, client).execute()
        }
    } catch (e: TimeoutCancellationException) {
        log.error { "The query of the data series $key timed out" }
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.error(e) { "The query of the data series $key failed: ${e.message}" }
        null
    }

    private fun clientFor(dataType: ElasticsearchDataType): ElasticsearchDataClient = when (dataType) {
        ElasticsearchDataType.EVENTS -> requireNotNull(eventsClient) { "The Elasticsearch events provider is not enabled" }
        ElasticsearchDataType.METERS -> requireNotNull(metersClient) { "The Elasticsearch meters provider is not enabled" }
    }

    private companion object {

        const val ASCENDING = "asc"

        const val KEYWORD_TYPE = "keyword"

        const val DATE_TYPE = "date"

        val log = logger()
    }
}
