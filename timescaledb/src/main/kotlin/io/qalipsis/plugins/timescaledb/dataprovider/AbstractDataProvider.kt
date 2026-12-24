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

package io.qalipsis.plugins.timescaledb.dataprovider

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.validation.Validated
import io.qalipsis.api.logging.LoggerHelper.logger
import io.qalipsis.api.query.QueryDescription
import io.qalipsis.api.report.DataField
import io.r2dbc.pool.ConnectionPool
import io.r2dbc.spi.Connection
import kotlinx.coroutines.reactor.awaitSingleOrNull
import reactor.core.publisher.Flux
import java.time.Instant

@Validated
internal abstract class AbstractDataProvider(
    private val connectionPool: ConnectionPool,
    private val databaseSchema: String,
    private val databaseTable: String,
    private val queryGenerator: AbstractQueryGenerator,
    private val objectMapper: ObjectMapper,
    excludedTags: Set<String> = emptySet()
) {

    private val excludedTagsArray = excludedTags.toTypedArray()

    suspend fun createQuery(tenant: String?, query: QueryDescription): String {
        return objectMapper.writeValueAsString(queryGenerator.prepareQueries(tenant, query))
    }

    suspend fun listFields(tenant: String, name: String?): Collection<DataField> {
        return queryGenerator.queryFields
    }

    suspend fun searchNames(
        tenant: String,
        campaignKey: String?,
        filters: Collection<String>,
        size: Int,
    ): Collection<String> = searchNames(tenant, campaignKey, null, filters, size)

    /**
     * Searches the names of the data recorded by the campaign between [start] and [end]. Bounding the time lets
     * TimescaleDB read only the chunks of the period of the campaign, instead of the chunks of all the history.
     */
    protected suspend fun searchNamesInPeriod(
        tenant: String,
        campaignKey: String,
        start: Instant,
        end: Instant,
        filters: Collection<String>,
        size: Int,
    ): Collection<String> = searchNames(tenant, campaignKey, start..end, filters, size)

    private suspend fun searchNames(
        tenant: String,
        campaignKey: String?,
        period: ClosedRange<Instant>?,
        filters: Collection<String>,
        size: Int,
    ): Collection<String> {
        val params = mutableMapOf<String, Any>()
        params["$1"] = tenant
        val scope = StringBuilder(""""tenant" = $1 AND "campaign" IS NOT NULL""")
        var nextBindingIndex = 2
        if (!campaignKey.isNullOrBlank()) {
            val binding = "\$${nextBindingIndex++}"
            params[binding] = campaignKey
            scope.append(""" AND "campaign" = $binding""")
        }
        if (period != null) {
            val startBinding = "\$${nextBindingIndex++}"
            val endBinding = "\$${nextBindingIndex++}"
            params[startBinding] = period.start
            params[endBinding] = period.endInclusive
            scope.append(""" AND "timestamp" BETWEEN $startBinding AND $endBinding""")
        }
        val nameFilter = if (filters.isNotEmpty()) {
            val binding = "\$${nextBindingIndex++}"
            params[binding] = filters.map(this::convertWildcards).toTypedArray()
            """ AND "name" ILIKE any (array[$binding])"""
        } else ""
        // A table holds many rows for few names: the distinct names are walked from one to the next through the index
        // on the tenant and name, instead of reading all the rows, then filtered.
        val query = """WITH RECURSIVE names AS (
            |(SELECT "name" FROM ${databaseSchema}.${databaseTable} WHERE $scope ORDER BY "name" LIMIT 1)
            |UNION ALL
            |SELECT (SELECT e."name" FROM ${databaseSchema}.${databaseTable} AS e WHERE $scope AND e."name" > n."name" ORDER BY e."name" LIMIT 1)
            |FROM names AS n WHERE n."name" IS NOT NULL)
            |SELECT "name" FROM names WHERE "name" IS NOT NULL$nameFilter ORDER BY "name" LIMIT $size""".trimMargin()

        log.debug { "Acquiring a connection" }
        return Flux.usingWhen(
            connectionPool.create()
                .doOnNext { log.debug { "Acquired a connection" } },
            { connection ->
                log.debug { "Executing the SQL query: $query" }
                Flux.from(
                    connection.createStatement(query)
                        .also {
                            params.forEach { (binding, value) ->
                                log.trace { "Binding $binding to $value" }
                                it.bind(binding, value)
                            }
                        }.execute()
                ).flatMap { result ->
                    result.map { row, _ -> row.get("name", String::class.java) }
                }
            },
            Connection::close
        ).collectList().awaitSingleOrNull().orEmpty().also {
            log.debug { "Found ${it.size} names" }
        }
    }

    /**
     * Searches the tags and their values in the [TAGS_SEARCH_MAX_RECORDS] most recent records of the tenant from the
     * last [TAGS_SEARCH_PERIOD], returning at most [TAGS_SEARCH_MAX_VALUES] values per tag.
     */
    suspend fun searchTagsAndValues(
        tenant: String,
        name: String?,
        filters: Collection<String>,
        size: Int
    ): Map<String, Collection<String>> {
        val params = mutableMapOf<String, Any>()
        params["$1"] = tenant
        params["$2"] = excludedTagsArray
        var nextBindingIndex = 3
        val nameScope = if (!name.isNullOrBlank()) {
            val binding = "\$${nextBindingIndex++}"
            params[binding] = name.trim()
            """ AND "name" = $binding"""
        } else ""
        val tagFilter = if (filters.isNotEmpty()) {
            val binding = "\$${nextBindingIndex++}"
            params[binding] = filters.map(this::convertWildcards).toTypedArray()
            """ AND (tags.key ILIKE any (array[$binding]) OR tags.value ILIKE any (array[$binding]))"""
        } else ""
        // The tags are only searched in a sample of the most recent records, so that the memory and time of the query
        // do not grow with the volume of the table.
        val query = """SELECT tags.key AS "key", (array_agg(DISTINCT tags.value ORDER BY tags.value))[1:$TAGS_SEARCH_MAX_VALUES] AS "values"
            |FROM (SELECT "tags" FROM ${databaseSchema}.${databaseTable}
            |WHERE "tenant" = $1 AND "campaign" IS NOT NULL$nameScope AND "timestamp" >= now() - interval '$TAGS_SEARCH_PERIOD'
            |ORDER BY "timestamp" DESC LIMIT $TAGS_SEARCH_MAX_RECORDS) AS e, lateral jsonb_each_text(e.tags) AS tags
            |WHERE tags.value <> '' AND tags.key <> all (array[$2])$tagFilter
            |GROUP BY tags.key ORDER BY tags.key LIMIT $size""".trimMargin()

        log.debug { "Acquiring a connection" }
        return Flux.usingWhen(
            connectionPool.create()
                .doOnNext { log.debug { "Acquired a connection" } },
            { connection ->
                log.debug { "Executing the SQL query: $query" }
                Flux.from(
                    connection.createStatement(query)
                        .also {
                            params.forEach { (binding, value) ->
                                log.trace { "Binding $binding to $value" }
                                it.bind(binding, value)
                            }
                        }.execute()
                ).flatMap { result ->
                    result.map { row, _ ->
                        row.get("key", String::class.java)!! to
                                row.get("values", Array<String>::class.java).orEmpty().toList()
                    }
                }
            },
            Connection::close
        ).collectList().awaitSingleOrNull()?.toMap().orEmpty().also {
            log.debug { "Found ${it.size} tags and values" }
        }
    }

    private fun convertWildcards(clause: String) = clause.replace('*', '%').replace('?', '_')

    internal companion object {

        /**
         * Period of the most recent records in which the tags are searched.
         */
        const val TAGS_SEARCH_PERIOD = "7 days"

        /**
         * Maximal number of the most recent records of the period in which the tags are searched.
         */
        const val TAGS_SEARCH_MAX_RECORDS = 50_000

        /**
         * Maximal number of values returned for a tag.
         */
        const val TAGS_SEARCH_MAX_VALUES = 100

        private val log = logger()
    }

}