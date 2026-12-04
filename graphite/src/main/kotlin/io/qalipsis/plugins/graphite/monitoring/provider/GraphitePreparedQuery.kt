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

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import io.qalipsis.api.query.QueryAggregationOperator

/**
 * Type of data stored in Graphite.
 *
 * @property discriminatorTag tag that only the series of this type carry, since events and meters may share the
 * same path prefix
 */
internal enum class GraphiteDataType(val discriminatorTag: String) {
    EVENT("level"),
    METER("measurement")
}

/**
 * Part of the result of an aggregation, computed by Graphite for each time-bucket and campaign.
 * [RAW] designates the non-aggregated points, when the aggregation can only be computed by the client.
 */
internal enum class AggregationComponent {
    COUNT, SUM, MIN, MAX, SUM_OF_SQUARES, RAW
}

/**
 * Serialized envelope of the queries prepared from a [io.qalipsis.api.query.QueryDescription], persisted by the
 * Head and executed by [GraphiteTimeSeriesDataProvider].
 *
 * The target expressions contain the placeholders [CONTEXT_PLACEHOLDER] (additional tag expressions of the
 * execution context: tenant, campaigns, scenarios, zones) and [TIMEFRAME_PLACEHOLDER] (size of the time-buckets),
 * replaced at execution time.
 *
 * The format is versioned with [version]: unknown properties are ignored and new properties must have a default
 * value, so that the queries persisted by former versions can still be executed.
 *
 * @property dataType type of the data to query
 * @property tenant tenant for which the query was prepared, for information only: the tenant of the execution
 * context is always the one applied
 * @property fieldName name of the field to aggregate, if any
 * @property aggregation aggregation to compute in each time-bucket
 * @property timeframeSeconds default size of the time-buckets, in seconds
 * @property aggregationTargets Graphite targets to render the components of the aggregation
 * @property retrievalTarget Graphite target to render the records
 *
 * @author Eric Jessé
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
internal data class GraphitePreparedQuery(
    val version: Int = CURRENT_VERSION,
    val dataType: GraphiteDataType,
    val tenant: String? = null,
    val fieldName: String? = null,
    val aggregation: QueryAggregationOperator = QueryAggregationOperator.COUNT,
    val timeframeSeconds: Long = DEFAULT_TIMEFRAME_SECONDS,
    val aggregationTargets: Map<AggregationComponent, String> = emptyMap(),
    val retrievalTarget: String
) {

    companion object {

        const val CURRENT_VERSION = 1

        const val DEFAULT_TIMEFRAME_SECONDS = 10L

        const val CONTEXT_PLACEHOLDER = "%context%"

        const val TIMEFRAME_PLACEHOLDER = "%timeframe%"

        private val objectMapper = jacksonObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)

        fun deserialize(serialized: String): GraphitePreparedQuery {
            val query = objectMapper.readValue<GraphitePreparedQuery>(serialized)
            require(query.version <= CURRENT_VERSION) {
                "The Graphite query of version ${query.version} cannot be executed by this version of the plugin, which supports up to the version $CURRENT_VERSION"
            }
            return query
        }
    }

    fun serialize(): String = objectMapper.writeValueAsString(this)
}
