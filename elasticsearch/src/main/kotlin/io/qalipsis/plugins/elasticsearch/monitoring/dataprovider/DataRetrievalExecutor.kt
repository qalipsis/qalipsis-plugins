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
import io.qalipsis.api.query.Page
import io.qalipsis.api.report.TimeSeriesRecord
import kotlin.math.ceil
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * Executor of the retrieval of a page of records, counting and selecting the records concurrently.
 *
 * @property page 0-based index of the page to retrieve
 * @property size maximal count of records in the page
 * @property sort order of the records by timestamp, defaults to the one of the prepared query
 *
 * @author Eric Jessé
 */
internal class DataRetrievalExecutor(
    private val client: ElasticsearchDataClient,
    private val converter: TimeSeriesRecordConverter,
    private val preparedQuery: ElasticsearchPreparedQuery,
    private val scope: ExecutionScope,
    private val page: Int,
    private val size: Int,
    private val sort: String?
) : QueryExecutor<Page<TimeSeriesRecord>> {

    override suspend fun execute(): Page<TimeSeriesRecord> = coroutineScope {
        val query = ExecutionQueryBuilder.build(preparedQuery, scope)
        val countJob = async { client.count(query) }
        val selectJob = async { client.search(buildSelectRequest(query)) }

        val totalElements = countJob.await()
        val elements = selectJob.await().path("hits").path("hits").map { converter.convert(it.path("_source")) }
        Page(
            page = page,
            totalPages = ceil(totalElements.toDouble() / size.coerceAtLeast(1)).toInt(),
            totalElements = totalElements,
            elements = elements
        )
    }

    private fun buildSelectRequest(query: JsonNode) = QueryDsl.objectNode().apply {
        put("from", page * size)
        put("size", size)
        set<JsonNode>("query", query)
        putArray("sort").add(QueryDsl.sort(DocumentFields.TIMESTAMP, resolveOrder(), DATE_TYPE))
    }

    private fun resolveOrder(): String =
        sort?.trim()?.lowercase()?.takeIf { it in SUPPORTED_ORDERS } ?: preparedQuery.sortOrder

    private companion object {

        const val DATE_TYPE = "date"

        val SUPPORTED_ORDERS = setOf("asc", "desc")
    }
}
