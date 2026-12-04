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

package io.qalipsis.plugins.influxdb.dataprovider

import io.qalipsis.api.query.QueryClauseOperator

/**
 * Kind of column a clause applies to, deciding how the values are compared.
 */
internal enum class ColumnKind(val isField: Boolean) {
    MEASUREMENT(false),
    TAG(false),
    STRING_FIELD(true),
    NUMBER_FIELD(true),
    BOOLEAN_FIELD(true)
}

/**
 * Translator of a filter clause into a Flux predicate on the record `r`.
 *
 * The predicates on fields are guarded by an `exists` check, since they are evaluated after a pivot
 * where a record might not have all the fields. The negated predicates on tags are guarded the same way,
 * so that, like with the other storages, a record without the tag never matches a clause on it.
 *
 * The negations are expressed as conjunctions of `!=` and `!~` rather than with the operator `not`,
 * so that InfluxDB can push the filters on tags down to its storage engine.
 *
 * @author Eric Jessé
 */
internal class FluxClauseTranslator(private val measurementNameCodec: MeasurementNameCodec) {

    /**
     * Creates the Flux predicate for the column [columnName] of kind [kind], or fails when the operator
     * cannot apply to that kind of column or the value is not compatible.
     */
    fun translate(columnName: String, kind: ColumnKind, operator: QueryClauseOperator, value: String): String {
        val column = FluxLiterals.column(if (kind == ColumnKind.MEASUREMENT) MEASUREMENT_COLUMN else columnName)
        val predicate = when (operator) {
            QueryClauseOperator.IS -> equalsAny(column, kind, listOf(value))
            QueryClauseOperator.IS_NOT -> differsFromAll(column, kind, listOf(value))
            QueryClauseOperator.IS_IN -> equalsAny(column, kind, splitValues(value))
            QueryClauseOperator.IS_NOT_IN -> differsFromAll(column, kind, splitValues(value))
            QueryClauseOperator.IS_LIKE -> matches(column, kind, splitValues(value), "=~", " or ")
            QueryClauseOperator.IS_NOT_LIKE -> matches(column, kind, splitValues(value), "!~", " and ")
            QueryClauseOperator.IS_GREATER_THAN -> compare(column, kind, ">", value)
            QueryClauseOperator.IS_LOWER_THAN -> compare(column, kind, "<", value)
            QueryClauseOperator.IS_GREATER_OR_EQUAL_TO -> compare(column, kind, ">=", value)
            QueryClauseOperator.IS_LOWER_OR_EQUAL_TO -> compare(column, kind, "<=", value)
        }
        return if (kind.isField || (kind == ColumnKind.TAG && operator in NEGATIONS)) "(exists $column and $predicate)" else predicate
    }

    private fun splitValues(value: String): List<String> =
        value.split(VALUES_SEPARATOR).map(String::trim).filter(String::isNotEmpty)
            .also { require(it.isNotEmpty()) { "At least one value is expected" } }

    private fun equalsAny(column: String, kind: ColumnKind, values: Collection<String>): String =
        comparisons(column, kind, values, "==").joinToString(" or ", prefix = "(", postfix = ")")

    private fun differsFromAll(column: String, kind: ColumnKind, values: Collection<String>): String =
        comparisons(column, kind, values, "!=").joinToString(" and ", prefix = "(", postfix = ")")

    private fun comparisons(column: String, kind: ColumnKind, values: Collection<String>, operator: String): List<String> =
        when (kind) {
            ColumnKind.TAG -> values.flatMap(FluxLiterals::tagValueVariants).distinct()
                .map { "$column $operator ${FluxLiterals.string(it)}" }

            else -> values.map { "${typed(column, kind)} $operator ${literal(kind, it)}" }
        }

    private fun matches(
        column: String,
        kind: ColumnKind,
        patterns: Collection<String>,
        operator: String,
        separator: String
    ): String {
        require(kind == ColumnKind.MEASUREMENT || kind == ColumnKind.TAG || kind == ColumnKind.STRING_FIELD) {
            "The pattern matching cannot apply to non-textual values"
        }
        return patterns.joinToString(separator, prefix = "(", postfix = ")") { "$column $operator ${regex(kind, it)}" }
    }

    private fun compare(column: String, kind: ColumnKind, operator: String, value: String): String {
        require(kind != ColumnKind.BOOLEAN_FIELD) { "The boolean values cannot be compared with $operator" }
        return "(${typed(column, kind)} $operator ${literal(kind, value)})"
    }

    private fun typed(column: String, kind: ColumnKind) =
        if (kind == ColumnKind.NUMBER_FIELD) "float(v: $column)" else column

    private fun literal(kind: ColumnKind, value: String): String = when (kind) {
        ColumnKind.MEASUREMENT -> FluxLiterals.string(measurementNameCodec.encode(value.trim()))
        ColumnKind.NUMBER_FIELD -> FluxLiterals.float(value)
        ColumnKind.BOOLEAN_FIELD -> FluxLiterals.boolean(value)
        ColumnKind.TAG, ColumnKind.STRING_FIELD -> FluxLiterals.string(value)
    }

    private fun regex(kind: ColumnKind, pattern: String): String =
        if (kind == ColumnKind.MEASUREMENT) measurementNameCodec.regex(pattern) else FluxLiterals.wildcardRegex(pattern)

    companion object {

        const val MEASUREMENT_COLUMN = "_measurement"

        private const val VALUES_SEPARATOR = ','

        private val NEGATIONS = setOf(QueryClauseOperator.IS_NOT, QueryClauseOperator.IS_NOT_IN, QueryClauseOperator.IS_NOT_LIKE)
    }
}
