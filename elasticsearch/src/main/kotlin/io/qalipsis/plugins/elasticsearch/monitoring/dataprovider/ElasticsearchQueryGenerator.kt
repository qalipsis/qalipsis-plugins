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
import io.qalipsis.api.logging.LoggerHelper.logger
import io.qalipsis.api.query.QueryAggregationOperator
import io.qalipsis.api.query.QueryDescription

/**
 * Generator of [ElasticsearchPreparedQuery] from the [QueryDescription] of the data series.
 *
 * The field and the aggregation are validated here, so that the user gets the error when saving the data series
 * rather than when rendering a report.
 *
 * @author Eric Jessé
 */
internal class ElasticsearchQueryGenerator(private val schema: DocumentSchema) {

    private val clauseTranslator = ClauseTranslator(schema)

    fun prepare(tenant: String?, query: QueryDescription): ElasticsearchPreparedQuery {
        log.debug { "Creating the query for the tenant $tenant and $query" }
        val field = query.fieldName?.let {
            requireNotNull(schema.resolveField(it)) { "The field $it is not valid for a data series of type ${schema.dataType}" }
        }
        if (query.aggregationOperation != QueryAggregationOperator.COUNT) {
            require(field?.kind == FieldKind.NUMBER) { "The field ${query.fieldName} is not numeric and cannot be aggregated" }
        }
        // Only the records having a value for the field are considered.
        val fieldExistence = listOfNotNull(field?.let { QueryDsl.exists(it.path) })
        return ElasticsearchPreparedQuery(
            dataType = schema.dataType,
            tenant = tenant,
            filter = clauseTranslator.translate(query.filters, fieldExistence),
            fieldName = field?.name,
            fieldPath = field?.path,
            aggregation = query.aggregationOperation,
            metric = field?.let { metricAggregation(query.aggregationOperation, it.path) },
            timeframeMillis = query.timeframeUnit?.toMillis()
        ).also { log.debug { "Created the query $it" } }
    }

    /**
     * Translates the aggregation operation into an Elasticsearch metric aggregation, null meaning
     * that the count of documents applies.
     */
    private fun metricAggregation(operator: QueryAggregationOperator, path: String): JsonNode? =
        when (operator) {
            QueryAggregationOperator.COUNT -> null
            QueryAggregationOperator.AVERAGE -> fieldAggregation("avg", path)
            QueryAggregationOperator.MAX -> fieldAggregation("max", path)
            QueryAggregationOperator.MIN -> fieldAggregation("min", path)
            QueryAggregationOperator.SUM -> fieldAggregation("sum", path)
            QueryAggregationOperator.STANDARD_DEVIATION -> fieldAggregation("extended_stats", path)
            QueryAggregationOperator.PERCENTILE_99_9 -> percentiles(path, PERCENTILE_99_9)
            QueryAggregationOperator.PERCENTILE_99 -> percentiles(path, PERCENTILE_99)
            QueryAggregationOperator.PERCENTILE_75 -> percentiles(path, PERCENTILE_75)
        }

    private fun fieldAggregation(type: String, path: String): ObjectNode =
        QueryDsl.objectNode().apply { putObject(type).put("field", path) }

    private fun percentiles(path: String, percent: Double): ObjectNode =
        fieldAggregation("percentiles", path).apply { (get("percentiles") as ObjectNode).putArray("percents").add(percent) }

    private companion object {

        const val PERCENTILE_99_9 = 99.9

        const val PERCENTILE_99 = 99.0

        const val PERCENTILE_75 = 75.0

        val log = logger()
    }
}
