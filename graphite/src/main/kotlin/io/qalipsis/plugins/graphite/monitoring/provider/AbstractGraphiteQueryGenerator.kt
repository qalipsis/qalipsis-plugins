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

import io.qalipsis.api.logging.LoggerHelper.logger
import io.qalipsis.api.query.QueryAggregationOperator
import io.qalipsis.api.query.QueryClause
import io.qalipsis.api.query.QueryClauseOperator
import io.qalipsis.api.query.QueryDescription
import io.qalipsis.api.report.DataField
import io.qalipsis.plugins.graphite.monitoring.provider.GraphitePreparedQuery.Companion.CONTEXT_PLACEHOLDER
import io.qalipsis.plugins.graphite.monitoring.provider.GraphitePreparedQuery.Companion.DEFAULT_TIMEFRAME_SECONDS
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteTagExpressions.NAME_TAG
import java.math.BigDecimal

/**
 * Compiler of a [QueryDescription] into a [GraphitePreparedQuery], made of Graphite target expressions.
 *
 * The filters on the tags are translated into `seriesByTag` expressions (`=`, `!=`, `=~`, `!=~`), the filters on
 * the numeric value into `removeBelowValue` / `removeAboveValue`. What Graphite cannot express is rejected with an
 * [IllegalArgumentException] when preparing the query.
 *
 * @property dataType type of the data to query
 * @property prefix prefix of the paths of the series, as configured on the write path
 *
 * @author Eric Jessé
 */
internal abstract class AbstractGraphiteQueryGenerator(
    private val dataType: GraphiteDataType,
    protected val prefix: String
) {

    /**
     * Fields known for the data type, independently of the stored data.
     */
    abstract val fields: List<DataField>

    /**
     * Prepares the queries to aggregate and retrieve the data matching the [query].
     */
    fun prepareQuery(tenant: String?, query: QueryDescription): GraphitePreparedQuery {
        log.debug { "Creating the Graphite queries for the tenant $tenant and $query" }
        validateFieldAndAggregation(query.fieldName, query.aggregationOperation)
        val translatedClauses = query.filters.map(::translateClause)
        val tagExpressions = scopeExpressions() + translatedClauses.filterIsInstance<TagExpression>().flatMap { it.expressions }
        val valueFilters = translatedClauses.filterIsInstance<ValueFilter>().map { it.template }

        val aggregatedSeries = filterValues(
            GraphiteTagExpressions.seriesByTag(tagExpressions + fieldExpressions(query.fieldName), CONTEXT_PLACEHOLDER),
            valueFilters
        )
        val retrievedSeries = filterValues(
            GraphiteTagExpressions.seriesByTag(tagExpressions + retrievalFieldExpressions(query.fieldName), CONTEXT_PLACEHOLDER),
            valueFilters
        )
        return GraphitePreparedQuery(
            dataType = dataType,
            tenant = tenant,
            fieldName = query.fieldName,
            aggregation = query.aggregationOperation,
            timeframeSeconds = query.timeframeUnit?.let { timeframe ->
                timeframe.seconds + (if (timeframe.nano > 0) 1 else 0)
            }?.coerceAtLeast(1) ?: DEFAULT_TIMEFRAME_SECONDS,
            aggregationTargets = buildAggregationTargets(query.aggregationOperation, aggregatedSeries),
            retrievalTarget = retrievedSeries
        ).also { log.debug { "Created the Graphite queries $it" } }
    }

    /**
     * Expressions selecting all the series of the data type, whatever the filters.
     */
    fun scopeExpressions() = listOf(
        GraphiteTagExpressions.startsWith(NAME_TAG, prefix),
        GraphiteTagExpressions.isPresent(dataType.discriminatorTag)
    )

    private fun validateFieldAndAggregation(fieldName: String?, aggregation: QueryAggregationOperator) {
        require(fieldName == null || isValidFieldName(fieldName)) {
            "The field $fieldName is not valid for a data series of type $dataType"
        }
        require(aggregation == QueryAggregationOperator.COUNT || isNumericFieldName(fieldName)) {
            "The field $fieldName is not numeric and cannot be aggregated"
        }
    }

    protected abstract fun isValidFieldName(fieldName: String): Boolean

    protected abstract fun isNumericFieldName(fieldName: String?): Boolean

    /**
     * Expressions restricting the aggregated series to the ones storing the field.
     */
    protected abstract fun fieldExpressions(fieldName: String?): List<String>

    /**
     * Expressions restricting the retrieved series according to the field.
     */
    protected abstract fun retrievalFieldExpressions(fieldName: String?): List<String>

    protected abstract fun buildAggregationTargets(
        aggregation: QueryAggregationOperator,
        series: String
    ): Map<AggregationComponent, String>

    /**
     * Translates a filter on the value of a field into a template of Graphite function, where [SERIES_PLACEHOLDER]
     * is the filtered series.
     */
    protected abstract fun translateValueFilter(clause: QueryClause): String

    private fun translateClause(clause: QueryClause): TranslatedClause = when {
        clause.name == NAME_TAG -> TagExpression(translateTagClause(NAME_TAG, clause, prefix))
        fields.any { it.name == clause.name } -> ValueFilter(translateValueFilter(clause))
        else -> TagExpression(translateTagClause(tagKey(clause.name), clause))
    }

    private fun tagKey(clauseName: String) = when {
        clauseName.startsWith(TAG_PREFIX) -> clauseName.substringAfter(TAG_PREFIX)
        clauseName.startsWith(TAGS_PREFIX) -> clauseName.substringAfter(TAGS_PREFIX)
        else -> clauseName
    }

    /**
     * Translates the [clause] on a tag into expressions of `seriesByTag`. Since Graphite considers that a negated
     * expression matches the series without the tag, the presence of the tag is additionally required, so that
     * - as with a relational database - a series without the tag never matches a clause on it.
     */
    private fun translateTagClause(tag: String, clause: QueryClause, valuePrefix: String = ""): List<String> {
        val values by lazy { clause.value.split(VALUES_SEPARATOR).map { it.trim() }.filter { it.isNotEmpty() } }
        return when (clause.operator) {
            QueryClauseOperator.IS -> listOf(GraphiteTagExpressions.isEqualTo(tag, valuePrefix + clause.value))
            QueryClauseOperator.IS_NOT -> negated(tag, GraphiteTagExpressions.isNotEqualTo(tag, valuePrefix + clause.value))
            QueryClauseOperator.IS_IN -> listOf(GraphiteTagExpressions.isIn(tag, values, valuePrefix))
            QueryClauseOperator.IS_NOT_IN -> negated(tag, GraphiteTagExpressions.isNotIn(tag, values, valuePrefix))
            QueryClauseOperator.IS_LIKE -> listOf(GraphiteTagExpressions.isLike(tag, values, valuePrefix))
            QueryClauseOperator.IS_NOT_LIKE -> negated(tag, GraphiteTagExpressions.isNotLike(tag, values, valuePrefix))
            else -> throw IllegalArgumentException(
                "The operator ${clause.operator} is not supported on the tag ${clause.name}: Graphite only compares tags as strings"
            )
        }
    }

    private fun negated(tag: String, expression: String) = listOf(expression, GraphiteTagExpressions.isPresent(tag))

    /**
     * Translates the comparison of the numeric value with the [clause] into a Graphite function removing the
     * points that do not match. The strict comparisons use the closest double value, which is equivalent.
     */
    protected fun translateNumericComparison(clause: QueryClause): String {
        val threshold = requireNotNull(clause.value.trim().toDoubleOrNull()) {
            "The value ${clause.value} of the filter on ${clause.name} is not a number"
        }
        return when (clause.operator) {
            QueryClauseOperator.IS -> removeBelow(removeAbove(SERIES_PLACEHOLDER, threshold), threshold)
            QueryClauseOperator.IS_GREATER_OR_EQUAL_TO -> removeBelow(SERIES_PLACEHOLDER, threshold)
            QueryClauseOperator.IS_GREATER_THAN -> removeBelow(SERIES_PLACEHOLDER, Math.nextUp(threshold))
            QueryClauseOperator.IS_LOWER_OR_EQUAL_TO -> removeAbove(SERIES_PLACEHOLDER, threshold)
            QueryClauseOperator.IS_LOWER_THAN -> removeAbove(SERIES_PLACEHOLDER, Math.nextDown(threshold))
            else -> throw IllegalArgumentException(
                "The operator ${clause.operator} is not supported on the numeric field ${clause.name} with Graphite"
            )
        }
    }

    private fun removeBelow(series: String, threshold: Double) = "removeBelowValue($series,${format(threshold)})"

    private fun removeAbove(series: String, threshold: Double) = "removeAboveValue($series,${format(threshold)})"

    private fun format(value: Double) = BigDecimal(value).toPlainString()

    private fun filterValues(series: String, valueFilters: List<String>) =
        valueFilters.fold(series) { filtered, filter -> filter.replace(SERIES_PLACEHOLDER, filtered) }

    private sealed interface TranslatedClause

    private data class TagExpression(val expressions: List<String>) : TranslatedClause

    private data class ValueFilter(val template: String) : TranslatedClause

    companion object {

        const val SERIES_PLACEHOLDER = "%series%"

        private const val TAG_PREFIX = "tag."

        private const val TAGS_PREFIX = "tags."

        private const val VALUES_SEPARATOR = ','

        private val log = logger()
    }
}
