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
import io.qalipsis.api.query.QueryClause
import io.qalipsis.api.query.QueryClauseOperator

/**
 * Translator of the [QueryClause]s into a boolean query of the Elasticsearch query DSL.
 *
 * Every [QueryClauseOperator] is supported, but not on every kind of field: the unsupported combinations
 * (comparisons on texts, any operator on geo-points or ranges...) are rejected with an [IllegalArgumentException].
 *
 * @author Eric Jessé
 */
internal class ClauseTranslator(private val schema: DocumentSchema) {

    /**
     * Translates the [clauses] into a boolean query, adding the [additionalFilters] to the mandatory clauses.
     */
    fun translate(clauses: Collection<QueryClause>, additionalFilters: Collection<JsonNode> = emptyList()): ObjectNode {
        val filters = additionalFilters.toMutableList()
        val mustNot = mutableListOf<JsonNode>()
        clauses.forEach { clause ->
            val field = schema.resolveClauseField(clause.name.trim())
            val (query, negated) = translate(field, clause.operator, clause.value)
            if (negated) mustNot.add(query) else filters.add(query)
        }
        return QueryDsl.bool(filter = filters, mustNot = mustNot)
    }

    /**
     * Translates a single clause, returning the query and whether it should be negated.
     */
    private fun translate(field: DocumentField, operator: QueryClauseOperator, value: String): Pair<JsonNode, Boolean> =
        when (operator) {
            QueryClauseOperator.IS -> equalTo(field, value) to false
            QueryClauseOperator.IS_NOT -> equalTo(field, value) to true
            QueryClauseOperator.IS_IN -> anyOf(field, split(value)) to false
            QueryClauseOperator.IS_NOT_IN -> anyOf(field, split(value)) to true
            QueryClauseOperator.IS_LIKE -> like(field, split(value)) to false
            QueryClauseOperator.IS_NOT_LIKE -> like(field, split(value)) to true
            QueryClauseOperator.IS_GREATER_THAN -> compare(field, "gt", value) to false
            QueryClauseOperator.IS_LOWER_THAN -> compare(field, "lt", value) to false
            QueryClauseOperator.IS_GREATER_OR_EQUAL_TO -> compare(field, "gte", value) to false
            QueryClauseOperator.IS_LOWER_OR_EQUAL_TO -> compare(field, "lte", value) to false
        }

    private fun equalTo(field: DocumentField, value: String): JsonNode {
        val actualValue = validate(field, value)
        return if (field.filterKind == FieldKind.TEXT) {
            QueryDsl.matchPhrase(field.filterPath, actualValue)
        } else {
            QueryDsl.term(field.filterPath, actualValue)
        }
    }

    private fun anyOf(field: DocumentField, values: List<String>): JsonNode {
        val actualValues = values.map { validate(field, it) }
        return if (field.filterKind == FieldKind.TEXT) {
            QueryDsl.bool(should = actualValues.map { QueryDsl.matchPhrase(field.filterPath, it) })
        } else {
            QueryDsl.terms(field.filterPath, actualValues)
        }
    }

    private fun like(field: DocumentField, patterns: List<String>): JsonNode {
        require(field.filterKind in LIKE_KINDS) { "The field ${field.name} does not support the pattern matching" }
        val wildcards = patterns.map {
            QueryDsl.wildcard(field.filterPath, normalize(field, WildcardPatterns.toWildcard(it)))
        }
        return wildcards.singleOrNull() ?: QueryDsl.bool(should = wildcards)
    }

    private fun compare(field: DocumentField, operator: String, value: String): JsonNode {
        require(field.filterKind in COMPARABLE_KINDS) { "The field ${field.name} does not support the comparisons" }
        return QueryDsl.range(field.filterPath, operator, validate(field, value))
    }

    /**
     * Verifies that the value is compatible with the field and returns it as expected by Elasticsearch.
     */
    private fun validate(field: DocumentField, value: String): String {
        val actualValue = value.trim()
        when (field.filterKind) {
            FieldKind.OBJECT -> throw IllegalArgumentException("The field ${field.name} cannot be used to filter the data")
            FieldKind.NUMBER -> requireNotNull(actualValue.toBigDecimalOrNull()) { "The value $value of the field ${field.name} is not a number" }
            FieldKind.BOOLEAN -> requireNotNull(actualValue.lowercase().toBooleanStrictOrNull()) { "The value $value of the field ${field.name} is not a boolean" }
            else -> Unit
        }
        return normalize(field, actualValue)
    }

    private fun normalize(field: DocumentField, value: String) =
        if (field.filterKind.lowercase || field.filterKind == FieldKind.BOOLEAN) value.lowercase() else value

    private fun split(value: String) = value.split(VALUES_SEPARATOR).map(String::trim).filter(String::isNotEmpty)

    private companion object {

        const val VALUES_SEPARATOR = ','

        val LIKE_KINDS = setOf(FieldKind.NORMALIZED_KEYWORD, FieldKind.KEYWORD, FieldKind.TEXT)

        val COMPARABLE_KINDS = setOf(FieldKind.NORMALIZED_KEYWORD, FieldKind.KEYWORD, FieldKind.NUMBER, FieldKind.DATE)
    }
}
