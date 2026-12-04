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

import io.qalipsis.api.logging.LoggerHelper.logger
import io.qalipsis.api.query.QueryAggregationOperator
import io.qalipsis.api.query.QueryClause
import io.qalipsis.api.query.QueryDescription
import io.qalipsis.api.report.DataField

/**
 * Generator of the Flux queries for a [QueryDescription], producing an [InfluxDbPreparedQuery].
 *
 * The filters on tags and names are applied before the pivot of the fields, so that InfluxDB can push them down
 * to its storage engine; the filters on fields are applied after the pivot, on complete records.
 *
 * @author Eric Jessé
 */
internal abstract class AbstractFluxQueryGenerator(
    private val dataType: DataType,
    measurementNameCodec: MeasurementNameCodec
) {

    private val clauseTranslator = FluxClauseTranslator(measurementNameCodec)

    /**
     * Fields that can be used for aggregations and filters, when no better knowledge is available.
     */
    abstract val queryFields: List<DataField>

    /**
     * Returns the kind of the field named [name], or null when [name] is not a field.
     */
    abstract fun fieldKind(name: String): ColumnKind?

    /**
     * Predicates on tags always applied to the records.
     */
    protected open val mandatoryPredicates: List<String> = emptyList()

    /**
     * Pipeline applied to the records before they are merged, to make the column types consistent.
     */
    protected open val recordsNormalization: String? = null

    /**
     * Builds the aggregation query from the [source] of the records.
     */
    protected abstract fun buildAggregationQuery(
        source: String,
        query: QueryDescription,
        fieldPredicates: List<String>
    ): String

    /**
     * Prepares the queries to aggregate, count and retrieve the records matching [query],
     * failing when the field, the aggregation or a clause is not supported.
     */
    fun prepareQuery(query: QueryDescription): InfluxDbPreparedQuery {
        log.debug { "Creating the queries for $query" }
        validate(query)
        val (fieldClauses, tagClauses) = query.filters.partition { fieldKind(it.name) != null }
        val fieldPredicates = fieldClauses.map { clauseTranslator.translate(it.name, fieldKind(it.name)!!, it.operator, it.value) }
        val source = buildSource(tagClauses)
        val records = buildRecordsQuery(source, query.fieldName, fieldPredicates)
        // Without filter on the fields, the records can be selected and counted without pivoting them.
        val anchor = if (fieldPredicates.isEmpty()) buildAnchorQuery(source, query.fieldName) else null
        return InfluxDbPreparedQuery(
            version = InfluxDbPreparedQuery.CURRENT_VERSION,
            dataType = dataType,
            aggregationQuery = buildAggregationQuery(source, query, fieldPredicates),
            countQuery = anchor?.let { "$it\n  |> count()\n  |> group()\n  |> sum()" }
                ?: "$records\n  |> count(column: \"$MEASUREMENT_COLUMN\")",
            retrievalQuery = "$records\n  |> sort(columns: [\"_time\"], desc: ${FluxPlaceholders.DESCENDING})" +
                    "\n  |> limit(n: ${FluxPlaceholders.LIMIT}, offset: ${FluxPlaceholders.OFFSET})",
            pageQuery = anchor?.let {
                listOf(
                    it,
                    """|> keep(columns: ["_time"])""",
                    "|> group()",
                    """|> sort(columns: ["_time"], desc: ${FluxPlaceholders.DESCENDING})""",
                    "|> limit(n: ${FluxPlaceholders.LIMIT}, offset: ${FluxPlaceholders.OFFSET})"
                ).joinToString("\n  ")
            }
        ).also { log.debug { "Created the queries $it" } }
    }

    /**
     * Builds the query returning one row with a `_value` per record, without pivot: the rows of the field [fieldName]
     * when specified, otherwise one row per time of each series, whatever the number of fields of the records.
     */
    private fun buildAnchorQuery(source: String, fieldName: String?): String {
        val selection = if (fieldName != null) {
            listOf("|> filter(fn: (r) => r[\"_field\"] == ${FluxLiterals.string(fieldName)})")
        } else {
            listOf(
                """|> drop(columns: ["_value", "_field", "_start", "_stop"])""",
                """|> unique(column: "_time")""",
                """|> set(key: "_value", value: "")"""
            )
        }
        return (listOf(source) + selection).joinToString("\n  ")
    }

    private fun validate(query: QueryDescription) {
        query.fieldName?.let { fieldName ->
            require(fieldKind(fieldName) != null) { "The field $fieldName is not valid for a data series of type $dataType" }
        }
        if (query.aggregationOperation != QueryAggregationOperator.COUNT) {
            require(query.fieldName?.let(::fieldKind) == ColumnKind.NUMBER_FIELD) {
                "The field ${query.fieldName} is not numeric and cannot be aggregated"
            }
        }
    }

    /**
     * Builds the source of the records: the bucket, the time range, the execution context and the filters on tags.
     */
    private fun buildSource(tagClauses: Collection<QueryClause>): String {
        val predicates = mandatoryPredicates + tagClauses.map(::translateTagClause)
        return listOfNotNull(
            "from(bucket: ${FluxPlaceholders.BUCKET})",
            "|> range(start: ${FluxPlaceholders.START}, stop: ${FluxPlaceholders.STOP})",
            "${FluxPlaceholders.CONTEXT_FILTERS}",
            predicates.takeIf { it.isNotEmpty() }?.let { "|> filter(fn: (r) => ${it.joinToString(" and ")})" }
        ).joinToString("\n  ")
    }

    private fun translateTagClause(clause: QueryClause): String = if (clause.name == NAME_CLAUSE) {
        clauseTranslator.translate(clause.name, ColumnKind.MEASUREMENT, clause.operator, clause.value)
    } else {
        val tagKey = TAG_PREFIXES.firstOrNull { clause.name.startsWith(it) }
            ?.let { clause.name.substringAfter(it) } ?: clause.name
        clauseTranslator.translate(tagKey, ColumnKind.TAG, clause.operator, clause.value)
    }

    /**
     * Builds the query returning the complete records, with one row per point, merged into a single table.
     */
    private fun buildRecordsQuery(source: String, fieldName: String?, fieldPredicates: List<String>): String =
        listOfNotNull(source, PIVOT, filterOnFields(fieldName, fieldPredicates), recordsNormalization, "|> group()")
            .joinToString("\n  ")

    /**
     * Creates the filter on the fields of the pivoted records, or null when there is none.
     */
    protected fun filterOnFields(fieldName: String?, fieldPredicates: List<String>): String? {
        val predicates = fieldPredicates + listOfNotNull(fieldName?.let { "exists ${FluxLiterals.column(it)}" })
        return predicates.takeIf { it.isNotEmpty() }?.let { "|> filter(fn: (r) => ${it.joinToString(" and ")})" }
    }

    /**
     * Selects the values of the records as a `_value` column computed by [valueExpression] for the field [fieldName],
     * keeping the columns [columns]. The records are pivoted only when required, to keep the query as cheap as possible.
     *
     * @param valueExpression creates the expression of the value from the column of the field, null to have no value
     */
    protected fun selectValues(
        fieldName: String?,
        fieldPredicates: List<String>,
        columns: Collection<String>,
        valueExpression: (fieldColumn: String?) -> String?
    ): String {
        val requiresPivot = fieldName == null || fieldPredicates.isNotEmpty()
        val (selection, fieldColumn) = if (requiresPivot) {
            listOfNotNull(PIVOT, filterOnFields(fieldName, fieldPredicates)) to fieldName?.let(FluxLiterals::column)
        } else {
            listOf("|> filter(fn: (r) => r[\"_field\"] == ${FluxLiterals.string(fieldName!!)})") to "r[\"_value\"]"
        }
        val mappedColumns = (listOf("_time") + columns).map { "$it: ${FluxLiterals.column(it)}" } +
                listOfNotNull(valueExpression(fieldColumn)?.let { "_value: $it" })
        return (selection + "|> map(fn: (r) => ({${mappedColumns.joinToString(", ")}}))").joinToString("\n  ")
    }

    companion object {

        const val MEASUREMENT_COLUMN = "_measurement"

        const val NAME_CLAUSE = "name"

        const val CAMPAIGN_COLUMN = "campaign"

        private val TAG_PREFIXES = listOf("tag.", "tags.")

        private const val PIVOT = """|> pivot(rowKey: ["_time"], columnKey: ["_field"], valueColumn: "_value")"""

        private val log = logger()
    }
}
