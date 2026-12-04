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

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import io.qalipsis.api.query.QueryAggregationOperator

/**
 * Query prepared by the metadata providers, serialized as JSON and persisted by the Head in the data series.
 *
 * It only contains the parts of the query that do not depend on the execution: the tenant, the campaigns,
 * the scenarios, the zones, the time range and the paging are added when the query is executed.
 *
 * The serialized form is versioned and has to remain backward compatible: new properties have to be optional,
 * and the existing ones must keep their meaning.
 *
 * @property version version of the serialization format
 * @property dataType type of the documents to query
 * @property tenant tenant that prepared the query, null for the default tenant; kept for traceability only,
 * the tenant of the execution context always applies
 * @property filter boolean query in the Elasticsearch query DSL, translated from the filters of the data series
 * and the existence of the aggregated field
 * @property fieldName name of the aggregated field, as exposed to the UI
 * @property fieldPath path of the aggregated field in the documents
 * @property aggregation aggregation operation requested in the data series
 * @property metric aggregation in the Elasticsearch query DSL computing the value of each time-bucket,
 * null to use the count of documents
 * @property timeframeMillis default size of the time-buckets, in milliseconds
 * @property sortOrder default order of the records by timestamp
 *
 * @author Eric Jessé
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
internal data class ElasticsearchPreparedQuery(
    val version: Int = CURRENT_VERSION,
    val dataType: ElasticsearchDataType,
    val tenant: String? = null,
    val filter: JsonNode,
    val fieldName: String? = null,
    val fieldPath: String? = null,
    val aggregation: QueryAggregationOperator = QueryAggregationOperator.COUNT,
    val metric: JsonNode? = null,
    val timeframeMillis: Long? = null,
    val sortOrder: String = DEFAULT_SORT_ORDER
) {

    companion object {

        const val CURRENT_VERSION = 1

        const val DEFAULT_SORT_ORDER = "desc"

        private val objectMapper: ObjectMapper = jacksonObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)

        /**
         * Deserializes a query from its JSON form, rejecting the versions that are not known yet.
         */
        fun deserialize(serialized: String): ElasticsearchPreparedQuery =
            objectMapper.readValue<ElasticsearchPreparedQuery>(serialized).also {
                require(it.version in 1..CURRENT_VERSION) { "The version ${it.version} of the prepared query is not supported" }
            }
    }

    fun serialize(): String = objectMapper.writeValueAsString(this)
}
