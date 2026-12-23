/*
 * QALIPSIS
 * Copyright (C) 2025 AERIS IT Solutions GmbH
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

package io.qalipsis.plugins.timescaledb.meter

import io.qalipsis.api.query.QueryClause
import io.qalipsis.api.query.QueryDescription
import io.qalipsis.api.report.DataField
import io.qalipsis.api.report.DataFieldType
import io.qalipsis.plugins.timescaledb.dataprovider.AbstractQueryGenerator
import io.qalipsis.plugins.timescaledb.dataprovider.DataType
import io.qalipsis.plugins.timescaledb.dataprovider.SerializableBoundParameter
import java.util.concurrent.TimeUnit

internal abstract class AbstractMeterQueryGenerator : AbstractQueryGenerator(
    dataType = DataType.METER,
    databaseTable = "meters",
    queryFields = FIELDS,
    numericFields = FIELDS.filter { it.type == DataFieldType.NUMBER }.map { it.name }.toSet(),
    booleanFields = FIELDS.filter { it.type == DataFieldType.BOOLEAN }.map { it.name }.toSet(),
    jsonFields = emptySet()
) {

    override fun isValidFieldName(fieldName: String): Boolean =
        super.isValidFieldName(fieldName) || isOtherField(fieldName)

    override fun isNumericFieldName(fieldName: String?): Boolean =
        super.isNumericFieldName(fieldName) || (fieldName != null && isOtherField(fieldName))

    override fun resolveParameterType(fieldName: String?, value: String): SerializableBoundParameter.Type =
        if (fieldName != null && isOtherField(fieldName)) {
            if (value.contains(',')) SerializableBoundParameter.Type.NUMBER_ARRAY else SerializableBoundParameter.Type.NUMBER
        } else {
            super.resolveParameterType(fieldName, value)
        }

    override fun appendFieldNotNullFilter(sql: StringBuilder, fieldName: String) {
        if (isOtherField(fieldName)) {
            sql.append(" AND meters.other->>'$fieldName' IS NOT NULL")
        } else {
            super.appendFieldNotNullFilter(sql, fieldName)
        }
    }

    override fun addClauses(
        queryClauses: Collection<QueryClause>,
        sql: StringBuilder,
        boundParametersCollector: (key: String, SerializableBoundParameter) -> Unit,
        nextIdentifierIndexSupplier: () -> Int
    ) {
        // Scope is stored in the tags JSON field; return period-level and campaign-level meters.
        sql.append(" AND meters.tags->>'scope' IN ('period', 'campaign')")
        sql.append(" %s") // Placeholder for additional filters (specific campaigns or scenarios)
        queryClauses.forEach { clause ->
            when {
                isOtherField(clause.name) -> {
                    sql.append(""" AND (meters.other->>'${clause.name}')::decimal""")
                    sql.append(
                        """ ${
                            convertComparator(
                                clause.name,
                                clause.operator,
                                clause.value,
                                boundParametersCollector,
                                nextIdentifierIndexSupplier()
                            )
                        }"""
                    )
                }

                clause.name == "name" || clause.name in SQL_COLUMN_FIELDS -> {
                    sql.append(""" AND meters.${clause.name}""")
                    sql.append(
                        """ ${
                            convertComparator(
                                clause.name,
                                clause.operator,
                                clause.value,
                                boundParametersCollector,
                                nextIdentifierIndexSupplier()
                            )
                        }"""
                    )
                }

                else -> {
                    val tagKey = when {
                        clause.name.startsWith("tag.") -> clause.name.substringAfter("tag.")
                        clause.name.startsWith("tags.") -> clause.name.substringAfter("tags.")
                        else -> clause.name
                    }
                    sql.append(
                        """ AND meters.tags->>${
                            bindTagKey(tagKey, boundParametersCollector, nextIdentifierIndexSupplier())
                        }"""
                    )
                    sql.append(
                        """ ${
                            convertComparator(
                                null,
                                clause.operator,
                                clause.value,
                                boundParametersCollector,
                                nextIdentifierIndexSupplier()
                            )
                        }"""
                    )
                }
            }
        }
    }

    override fun buildRootQueryForAggregation(
        query: QueryDescription,
        boundParameters: Map<String, SerializableBoundParameter>,
    ): StringBuilder {
        val schemaIdentifier = boundParameters[":schema"]!!.identifiers.first()
        val result = when {
            query.fieldName == null -> "NULL::decimal"
            isOtherField(query.fieldName!!) -> "(meters.other->>'${query.fieldName}')::decimal"
            else -> "meters.${query.fieldName}"
        }
        return StringBuilder("SELECT meters.timestamp AS bucket, $result AS result, meters.campaign AS campaign, meters.tags->>'scope' AS scope FROM ${schemaIdentifier}.meters")
    }

    override fun appendGroupingForAggregation(sql: StringBuilder) {
        // Meters are not aggregated; raw records are returned as-is.
    }

    override fun appendOrderingForAggregation(sql: StringBuilder) {
        sql.append(" ORDER BY meters.campaign, meters.timestamp")
    }

    /**
     * The names of the fields of the `other` JSONB column are written into the SQL statements,
     * they are therefore strictly validated.
     */
    private fun isOtherField(name: String): Boolean = name in OTHER_FIELDS || PERCENTILE_FIELD.matches(name)

    companion object {
        /**
         * Direct SQL columns on the meters table (not stored in the `other` JSONB).
         */
        val SQL_COLUMN_FIELDS = setOf("count", "value", "sum", "mean", "max")

        /**
         * Fixed field names stored as keys inside the `other` JSONB column.
         * Percentile fields (percentile_*) are also stored there but matched by prefix.
         */
        private val OTHER_FIELDS = setOf("active_tasks", "duration_nano")

        /**
         * Name of a percentile field stored in the `other` JSONB column, such as `percentile_99.0` or `percentile_99.9`.
         */
        private val PERCENTILE_FIELD = Regex("""percentile_\d{1,3}(\.\d{1,6})?""")

        /**
         * List of fields that can be used for aggregation and filters.
         * Fields not in [SQL_COLUMN_FIELDS] (active_tasks, duration_nano, percentile_*) are stored in the `other` JSONB.
         */
        val FIELDS = listOf(
            DataField("count", DataFieldType.NUMBER),
            DataField("value", DataFieldType.NUMBER),
            DataField("sum", DataFieldType.NUMBER),
            DataField("mean", DataFieldType.NUMBER),
            DataField("active_tasks", DataFieldType.NUMBER),
            DataField("duration_nano", DataFieldType.NUMBER, TimeUnit.NANOSECONDS.toString()),
            DataField("max", DataFieldType.NUMBER),
            DataField("other", DataFieldType.OBJECT)
        ).sortedBy { it.name }

    }

}