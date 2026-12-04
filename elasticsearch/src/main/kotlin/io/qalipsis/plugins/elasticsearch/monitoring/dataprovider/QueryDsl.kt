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
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode
import java.math.BigDecimal
import java.time.Instant

/**
 * Builders of the fragments of the Elasticsearch query DSL used by the data providers.
 *
 * @author Eric Jessé
 */
internal object QueryDsl {

    private const val EPOCH_MILLIS_FORMAT = "epoch_millis"

    private val factory = JsonNodeFactory.instance

    fun objectNode(): ObjectNode = factory.objectNode()

    fun matchAll(): ObjectNode = objectNode().apply { putObject("match_all") }

    fun term(field: String, value: String): ObjectNode = objectNode().apply { putObject("term").put(field, value) }

    fun terms(field: String, values: Collection<String>): ObjectNode =
        objectNode().apply { putObject("terms").putArray(field).apply { values.forEach(::add) } }

    fun exists(field: String): ObjectNode = objectNode().apply { putObject("exists").put("field", field) }

    fun wildcard(field: String, pattern: String): ObjectNode =
        objectNode().apply { putObject("wildcard").putObject(field).put("value", pattern) }

    fun matchPhrase(field: String, value: String): ObjectNode =
        objectNode().apply { putObject("match_phrase").put(field, value) }

    fun range(field: String, operator: String, value: String): ObjectNode =
        objectNode().apply { putObject("range").putObject(field).put(operator, value) }

    /**
     * Creates a range query including both [start] and [end].
     */
    fun timeRange(field: String, start: Instant, end: Instant): ObjectNode = objectNode().apply {
        putObject("range").putObject(field)
            .put("gte", start.toEpochMilli())
            .put("lte", end.toEpochMilli())
            .put("format", EPOCH_MILLIS_FORMAT)
    }

    /**
     * Creates a boolean query, at least one of the [should] clauses has to match when any is provided.
     */
    fun bool(
        filter: Collection<JsonNode> = emptyList(),
        mustNot: Collection<JsonNode> = emptyList(),
        should: Collection<JsonNode> = emptyList()
    ): ObjectNode = objectNode().apply {
        putObject("bool").apply {
            if (filter.isNotEmpty()) putArray("filter").addAll(filter)
            if (mustNot.isNotEmpty()) putArray("must_not").addAll(mustNot)
            if (should.isNotEmpty()) {
                putArray("should").addAll(should)
                put("minimum_should_match", 1)
            }
        }
    }

    /**
     * Creates a clause to sort ascending or descending on [field], tolerating the indices where it is not mapped.
     */
    fun sort(field: String, order: String, unmappedType: String): ObjectNode =
        objectNode().apply { putObject(field).put("order", order).put("unmapped_type", unmappedType) }

    /**
     * Creates a terms aggregation sorted by key.
     */
    fun termsAggregation(field: String, size: Int): ObjectNode = objectNode().apply {
        putObject("terms").put("field", field).put("size", size).putObject("order").put("_key", "asc")
    }

    /**
     * Creates a doc-value field to retrieve the date as epoch milliseconds.
     */
    fun epochMillisDocValue(field: String): ObjectNode =
        objectNode().put("field", field).put("format", EPOCH_MILLIS_FORMAT)

    /**
     * Returns the keys of the buckets of the aggregation [name] in the [response].
     */
    fun bucketKeys(response: JsonNode, name: String): List<String> =
        response.path("aggregations").path(name).path("buckets").map { it.path("key").asText() }

    /**
     * Converts a JSON value into a [BigDecimal], returns null when it is not a finite number.
     */
    fun JsonNode?.toBigDecimalOrNull(): BigDecimal? = when {
        this == null || isNull || isMissingNode -> null
        isNumber -> if (isFloatingPointNumber && !doubleValue().isFinite()) null else decimalValue()
        isTextual -> asText().toBigDecimalOrNull()
        else -> null
    }

    /**
     * Returns the first element when the node is an array, the node itself otherwise.
     */
    fun JsonNode.firstValue(): JsonNode? = if (isArray) firstOrNull() else this.takeUnless { it.isMissingNode }
}
