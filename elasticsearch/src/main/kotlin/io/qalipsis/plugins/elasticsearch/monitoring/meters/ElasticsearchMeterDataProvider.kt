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

package io.qalipsis.plugins.elasticsearch.monitoring.meters

import com.fasterxml.jackson.databind.JsonNode
import io.micronaut.context.annotation.Requirements
import io.micronaut.context.annotation.Requires
import io.micronaut.validation.Validated
import io.qalipsis.api.logging.LoggerHelper.logger
import io.qalipsis.api.report.DataField
import io.qalipsis.api.report.DataFieldType
import io.qalipsis.api.report.MeterMetadataProvider
import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.AbstractElasticsearchDataProvider
import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.DocumentFields
import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.ElasticsearchDataClient
import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.ElasticsearchDataClientFactory
import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.QueryDsl
import jakarta.inject.Named
import jakarta.inject.Singleton
import kotlinx.coroutines.CancellationException

/**
 * Implementation of [MeterMetadataProvider] for the meters stored in Elasticsearch.
 *
 * The fields of the meters are sparse: they are discovered from the mapping of the indices, then restricted
 * to the ones having values for the tenant (and the meter name if specified). When nothing can be discovered,
 * the complete list of the known statistics is returned.
 *
 * @author Eric Jessé
 */
@Singleton
@Requirements(
    Requires(env = ["standalone", "head"]),
    Requires(beans = [ElasticsearchMeterDataProviderConfiguration::class])
)
@Validated
internal class ElasticsearchMeterDataProvider(
    @Named(ElasticsearchDataClientFactory.METERS_DATA_CLIENT) client: ElasticsearchDataClient
) : AbstractElasticsearchDataProvider(
    client = client,
    schema = MeterDocumentSchema,
    excludedTags = setOf("minion", "dag")
), MeterMetadataProvider {

    override suspend fun listFields(tenant: String, name: String?): Collection<DataField> =
        try {
            discoverFields(tenant, name).ifEmpty { schema.dataFields }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn(e) { "The fields of the meters could not be discovered: ${e.message}" }
            schema.dataFields
        }

    private suspend fun discoverFields(tenant: String, name: String?): List<DataField> {
        val candidates = client.fieldNames("${DocumentFields.METRICS_PREFIX}*")
            .map { it.removePrefix(DocumentFields.METRICS_PREFIX) }
            .filter { MeterDocumentSchema.resolveField(it) != null }
            .sorted()
        if (candidates.isEmpty()) {
            return emptyList()
        }
        val request = aggregationRequest(QueryDsl.bool(filter = tenantScope(tenant, name)))
        request.putObject("aggs").apply {
            set<JsonNode>(TYPES_AGGREGATION, QueryDsl.termsAggregation(DocumentFields.METER_TYPE, MAX_TYPES))
            candidates.forEachIndexed { index, field ->
                putObject(fieldAggregationName(index)).set<JsonNode>("filter", QueryDsl.exists(DocumentFields.METRICS_PREFIX + field))
            }
        }
        val response = client.search(request)
        val isTimer = name != null && QueryDsl.bucketKeys(response, TYPES_AGGREGATION) == listOf(MeterDocumentSchema.TIMER_TYPE)
        return candidates.filterIndexed { index, _ ->
            response.path("aggregations").path(fieldAggregationName(index)).path("doc_count").asLong() > 0
        }.map { field ->
            val unit = MeterDocumentSchema.TIMER_UNIT.toString().takeIf { isTimer && MeterDocumentSchema.isTimerDuration(field) }
            DataField(field, DataFieldType.NUMBER, unit)
        }
    }

    private fun fieldAggregationName(index: Int) = "field_$index"

    private companion object {

        const val TYPES_AGGREGATION = "types"

        /**
         * Maximal count of meter types to consider.
         */
        const val MAX_TYPES = 10

        val log = logger()
    }
}
