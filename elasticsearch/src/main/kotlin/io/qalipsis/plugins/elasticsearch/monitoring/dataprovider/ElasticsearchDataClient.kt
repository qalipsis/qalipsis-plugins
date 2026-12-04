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
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import io.qalipsis.api.logging.LoggerHelper.logger
import java.time.Duration
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.http.util.EntityUtils
import org.elasticsearch.client.Request
import org.elasticsearch.client.Response
import org.elasticsearch.client.ResponseListener
import org.elasticsearch.client.RestClient

/**
 * Client to read the documents of a data type from Elasticsearch, wrapping the low-level [RestClient]
 * into suspending functions: no thread is blocked while waiting for the responses.
 *
 * All the requests apply to the indices matching `<indexPrefix>-*`, where the publishers write.
 *
 * @author Eric Jessé
 */
internal class ElasticsearchDataClient(
    private val restClient: RestClient,
    val configuration: ElasticsearchDataProviderConfiguration
) : AutoCloseable {

    private val indexPattern = "${configuration.indexPrefix}-*"

    private val objectMapper = ObjectMapper()

    private val versionLock = Mutex()

    @Volatile
    private var fixedIntervalSupported: Boolean? = null

    val queryTimeout: Duration
        get() = configuration.queryTimeout

    val maxRecords: Int
        get() = configuration.maxRecords

    /**
     * Executes a search request on the indices.
     */
    suspend fun search(body: JsonNode): JsonNode = perform(METHOD_POST, "/$indexPattern/_search", body)

    /**
     * Executes a search request on the indices and returns all the matching hits, read by pages of [maxRecords]
     * with the scroll API: unlike `from` and `size`, it is neither limited by the `max_result_window` of the indices
     * nor by the version of Elasticsearch. The sort of the [body] is preserved.
     */
    suspend fun searchAll(body: ObjectNode): List<JsonNode> {
        body.put("size", maxRecords)
        var response = perform(METHOD_POST, "/$indexPattern/_search", body, parameters = mapOf(SCROLL to SCROLL_KEEP_ALIVE))
        var scrollId = response.path(RESPONSE_SCROLL_ID).textValue()
        val hits = mutableListOf<JsonNode>()
        try {
            var page = response.path("hits").path("hits")
            while (page.size() > 0) {
                page.forEach(hits::add)
                if (page.size() < maxRecords || scrollId == null) break
                val next = QueryDsl.objectNode().put(SCROLL, SCROLL_KEEP_ALIVE).put(SCROLL_ID, scrollId)
                response = perform(METHOD_POST, "/_search/scroll", next, indexOptions = false)
                scrollId = response.path(RESPONSE_SCROLL_ID).textValue() ?: scrollId
                page = response.path("hits").path("hits")
            }
        } finally {
            scrollId?.let { clearScroll(it) }
        }
        return hits
    }

    /**
     * Releases the resources of the scroll, even when the calling coroutine is cancelled.
     */
    private suspend fun clearScroll(scrollId: String) {
        val body = QueryDsl.objectNode().apply { putArray(SCROLL_ID).add(scrollId) }
        withContext(NonCancellable) {
            runCatching { perform(METHOD_DELETE, "/_search/scroll", body, indexOptions = false) }
                .onFailure { log.debug(it) { "The scroll could not be cleared: ${it.message}" } }
        }
    }

    /**
     * Counts the documents of the indices matching the [query].
     */
    suspend fun count(query: JsonNode): Long =
        perform(METHOD_POST, "/$indexPattern/_count", QueryDsl.objectNode().set<JsonNode>("query", query))
            .path("count").asLong()

    /**
     * Lists the complete names of the mapped fields matching the [pattern], from the mapping of the indices.
     */
    suspend fun fieldNames(pattern: String): Set<String> =
        perform(METHOD_GET, "/$indexPattern/_mapping/field/$pattern")
            .findValues("full_name").map(JsonNode::asText).toSet()

    /**
     * Returns the size of the primary shards of the indices, in bytes.
     */
    suspend fun primaryStoreSize(): Long =
        perform(METHOD_GET, "/$indexPattern/_stats/store")
            .path("_all").path("primaries").path("store").path("size_in_bytes").asLong()

    /**
     * Returns true when the `date_histogram` aggregation supports the `fixed_interval` (Elasticsearch 7.2+),
     * false when the legacy `interval` has to be used.
     */
    suspend fun supportsFixedInterval(): Boolean = fixedIntervalSupported ?: versionLock.withLock {
        fixedIntervalSupported ?: detectFixedIntervalSupport().also { fixedIntervalSupported = it }
    }

    private suspend fun detectFixedIntervalSupport(): Boolean {
        val version = perform(METHOD_GET, "/", indexOptions = false).path("version").path("number").asText()
        log.debug { "Reading the data from Elasticsearch $version" }
        val (major, minor) = version.split('.').map { it.toIntOrNull() ?: 0 } + listOf(0, 0)
        return major > FIXED_INTERVAL_MAJOR_VERSION ||
                (major == FIXED_INTERVAL_MAJOR_VERSION && minor >= FIXED_INTERVAL_MINOR_VERSION)
    }

    private suspend fun perform(
        method: String,
        endpoint: String,
        body: JsonNode? = null,
        indexOptions: Boolean = true,
        parameters: Map<String, String> = emptyMap()
    ): JsonNode {
        val request = Request(method, endpoint)
        if (indexOptions) {
            // Missing indices are not an error, the result is then simply empty.
            request.addParameter("ignore_unavailable", "true")
            request.addParameter("allow_no_indices", "true")
        }
        parameters.forEach(request::addParameter)
        body?.let { request.setJsonEntity(objectMapper.writeValueAsString(it)) }
        log.trace { "Executing the request $method $endpoint with the body $body" }
        return objectMapper.readTree(execute(request))
    }

    private suspend fun execute(request: Request): ByteArray = suspendCancellableCoroutine { continuation ->
        val cancellable = restClient.performRequestAsync(request, object : ResponseListener {
            override fun onSuccess(response: Response) {
                val content = runCatching { EntityUtils.toByteArray(response.entity) }
                content.fold(continuation::resume, continuation::resumeWithException)
            }

            override fun onFailure(exception: Exception) {
                continuation.resumeWithException(exception)
            }
        })
        continuation.invokeOnCancellation { cancellable.cancel() }
    }

    override fun close() {
        restClient.close()
    }

    private companion object {

        const val METHOD_GET = "GET"

        const val METHOD_POST = "POST"

        const val METHOD_DELETE = "DELETE"

        const val SCROLL = "scroll"

        const val SCROLL_ID = "scroll_id"

        const val RESPONSE_SCROLL_ID = "_scroll_id"

        /**
         * Duration to keep the search context alive between two pages of a scroll.
         */
        const val SCROLL_KEEP_ALIVE = "1m"

        const val FIXED_INTERVAL_MAJOR_VERSION = 7

        const val FIXED_INTERVAL_MINOR_VERSION = 2

        val log = logger()
    }
}
