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

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.http.parameters
import io.qalipsis.api.logging.LoggerHelper.logger
import io.qalipsis.plugins.graphite.search.GraphiteHttpQueryException
import java.time.Instant
import java.util.Base64

/**
 * Non-blocking client of the HTTP API of Graphite-web, limited to the endpoints required by the read path:
 * `/render` and the tags auto-completion.
 *
 * @author Eric Jessé
 */
internal class GraphiteHttpApiClient(
    url: String,
    username: String?,
    password: String?,
    private val httpClient: HttpClient
) {

    private val rootUrl = url.trimEnd('/')

    private val authorization = username?.takeIf { it.isNotBlank() }?.let {
        "Basic " + Base64.getEncoder().encodeToString("$it:${password.orEmpty()}".toByteArray())
    }

    /**
     * Renders the [target] between [from] (exclusive) and [until] (inclusive), excluding the null points.
     */
    suspend fun render(target: String, from: Instant, until: Instant): List<GraphiteRenderedSeries> {
        log.debug { "Rendering $target from $from until $until" }
        val response = httpClient.submitForm(
            url = "$rootUrl/render",
            formParameters = parameters {
                append("target", target)
                append("from", "${from.epochSecond}")
                append("until", "${until.epochSecond}")
                append("format", "json")
                append("noNullPoints", "true")
            }
        ) { authorization?.let { header(HttpHeaders.Authorization, it) } }
        return objectMapper.readValue(successfulBody(response))
    }

    /**
     * Lists the names of the tags of the series matching all the [expressions], excluding the tags used in them.
     */
    suspend fun autoCompleteTags(expressions: Collection<String>, limit: Int): List<String> =
        autoComplete("tags", expressions, limit)

    /**
     * Lists the values of the [tag] in the series matching all the [expressions].
     */
    suspend fun autoCompleteValues(tag: String, expressions: Collection<String>, limit: Int): List<String> =
        autoComplete("values", expressions, limit, tag)

    private suspend fun autoComplete(
        endpoint: String,
        expressions: Collection<String>,
        limit: Int,
        tag: String? = null
    ): List<String> {
        log.debug { "Auto-completing the $endpoint of tag $tag with $expressions" }
        val response = httpClient.get("$rootUrl/tags/autoComplete/$endpoint") {
            url {
                tag?.let { parameters.append("tag", it) }
                parameters.appendAll("expr", expressions)
                parameters.append("limit", "$limit")
            }
            authorization?.let { header(HttpHeaders.Authorization, it) }
        }
        return objectMapper.readValue(successfulBody(response))
    }

    private suspend fun successfulBody(response: HttpResponse): String {
        val body = response.bodyAsText()
        if (!response.status.isSuccess()) {
            throw GraphiteHttpQueryException("The Graphite query failed with the HTTP status ${response.status.value}: $body")
        }
        return body
    }

    fun close() {
        httpClient.close()
    }

    private companion object {

        val objectMapper = jacksonObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)

        val log = logger()
    }
}

/**
 * Series as returned by the render API of Graphite, in JSON format.
 *
 * @property tags tags of the series, including its path as `name`
 * @property datapoints pairs of value and epoch second
 */
internal data class GraphiteRenderedSeries(
    val target: String = "",
    val tags: Map<String, String> = emptyMap(),
    val datapoints: List<List<Double?>> = emptyList()
) {

    /**
     * Non-null points of the series, as pairs of [Instant] and value.
     */
    fun points(): List<Pair<Instant, Double>> = datapoints.mapNotNull { point ->
        val value = point.getOrNull(VALUE_INDEX)
        val timestamp = point.getOrNull(TIMESTAMP_INDEX)
        if (value != null && timestamp != null) Instant.ofEpochSecond(timestamp.toLong()) to value else null
    }

    private companion object {
        const val VALUE_INDEX = 0
        const val TIMESTAMP_INDEX = 1
    }
}
