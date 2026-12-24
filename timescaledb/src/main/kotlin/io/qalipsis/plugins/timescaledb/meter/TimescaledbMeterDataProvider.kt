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

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.context.annotation.Requirements
import io.micronaut.context.annotation.Requires
import io.micronaut.validation.Validated
import io.qalipsis.api.meters.MeterType
import io.qalipsis.api.report.DataField
import io.qalipsis.api.report.DataFieldType
import io.qalipsis.api.report.MeterMetadataProvider
import io.qalipsis.plugins.timescaledb.dataprovider.AbstractDataProvider
import io.r2dbc.pool.ConnectionPool
import io.r2dbc.spi.Connection
import jakarta.inject.Named
import jakarta.inject.Singleton
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.reactor.awaitSingleOrNull
import reactor.core.publisher.Flux
import java.time.Instant

/**
 * Implementation of [AbstractDataProvider] for the meters in TimescaleDB.
 *
 * @author Eric Jessé
 */
@Singleton
@Requirements(
    Requires(env = ["standalone", "head"]),
    Requires(beans = [TimescaledbMeterDataProviderConfiguration::class])
)
@Validated
internal class TimescaledbMeterDataProvider(
    @Named("meter-data-provider") private val connectionPool: ConnectionPool,
    private val configuration: TimescaledbMeterDataProviderConfiguration,
    meterQueryGenerator: AbstractMeterQueryGenerator,
    objectMapper: ObjectMapper,
    private val statsRepository: MeterNameStatsRepository,
) : AbstractDataProvider(
    connectionPool = connectionPool,
    databaseSchema = configuration.schema,
    databaseTable = "meters",
    queryGenerator = meterQueryGenerator,
    objectMapper = objectMapper,
    excludedTags = setOf("minion", "dag")
), MeterMetadataProvider {

    /**
     * Returns the meter names from the cache when no campaign is specified, since the cache is not campaign-aware,
     * falling back to a live database query when the campaign is specified or the cache has no matching entry.
     */
    override suspend fun searchNames(
        tenant: String,
        campaignKey: String?,
        filters: Collection<String>,
        size: Int,
    ): Collection<String> {
        val cachedNames =
            if (campaignKey.isNullOrBlank()) statsRepository.findNames(tenant, filters, size) else emptyList()
        return cachedNames.ifEmpty { super<AbstractDataProvider>.searchNames(tenant, campaignKey, filters, size) }
    }

    /**
     * Searches the names of the meters of the campaign in the database, the cache of the names not being by campaign.
     */
    override suspend fun searchNames(
        tenant: String,
        campaignKey: String,
        start: Instant,
        end: Instant,
        filters: Collection<String>,
        size: Int,
    ): Collection<String> = searchNamesInPeriod(tenant, campaignKey, start, end, filters, size)

    /**
     * Returns the fields known to carry values for the given meter name, or for any meter of the tenant when
     * no name is provided, as long as cache entries exist, falling back to the full list of meter fields otherwise.
     * The percentile fields found in the cache are added, and when the meter is a timer, the duration fields
     * get the unit of its records.
     */
    override suspend fun listFields(tenant: String, name: String?): Collection<DataField> {
        val cachedFieldNames = name?.let { statsRepository.findFields(tenant, it) }
            ?: statsRepository.findAllFields(tenant)
        val fields = if (cachedFieldNames.isNotEmpty()) {
            AbstractMeterQueryGenerator.FIELDS.filter { it.name in cachedFieldNames } +
                    cachedFieldNames.filter { it.startsWith(PERCENTILE_PREFIX) }.sorted()
                        .map { DataField(it, DataFieldType.NUMBER) }
        } else {
            AbstractMeterQueryGenerator.FIELDS
        }
        val timerUnit = name?.let { findTimerUnit(tenant, it) } ?: return fields
        return fields.map { field ->
            if (field.name in TIMER_DURATION_FIELDS || field.name.startsWith(PERCENTILE_PREFIX)) {
                field.copy(unit = timerUnit)
            } else {
                field
            }
        }
    }

    /**
     * Returns the unit of the values of the timer with the given name, or null when the meter is not a timer.
     */
    private suspend fun findTimerUnit(tenant: String, name: String): String? {
        val sql = """
            SELECT coalesce(unit, '${DEFAULT_TIMER_UNIT}') AS unit FROM ${configuration.schema}.meters
            WHERE tenant = $1 AND name = $2 AND type = '${MeterType.TIMER.value}' LIMIT 1
        """.trimIndent()
        return Flux.usingWhen(
            connectionPool.create(),
            { connection ->
                Flux.from(connection.createStatement(sql).bind("$1", tenant).bind("$2", name).execute())
                    .flatMap { result -> result.map { row, _ -> row.get("unit", String::class.java) } }
            },
            Connection::close
        ).next().awaitSingleOrNull()
    }

    /**
     * Returns tag keys and distinct values for the given meter name, or for all the meters of the tenant when
     * no name is provided, from the cache when available, falling back to a live database query otherwise.
     */
    override suspend fun searchTagsAndValues(
        tenant: String,
        name: String?,
        filters: Collection<String>,
        size: Int,
    ): Map<String, Collection<String>> {
        val cachedTags = name?.let { statsRepository.findTags(tenant, it) } ?: statsRepository.findAllTags(tenant)
        return if (cachedTags.isNotEmpty()) {
            filterCachedTags(cachedTags, filters, size)
        } else {
            super.searchTagsAndValues(tenant, name, filters, size)
        }
    }

    private fun filterCachedTags(
        tags: Map<String, List<String>>,
        filters: Collection<String>,
        size: Int,
    ): Map<String, Collection<String>> {
        if (filters.isEmpty()) {
            return tags.entries.take(size).associate { (k, v) -> k to v }
        }
        val patterns = filters.map { it.replace('*', '%').replace('?', '_').lowercase() }
        return tags
            .filter { (key, values) ->
                patterns.any { pat ->
                    matchesPattern(key.lowercase(), pat) || values.any { matchesPattern(it.lowercase(), pat) }
                }
            }
            .entries
            .take(size)
            .associate { (k, v) -> k to v }
    }

    private fun matchesPattern(value: String, pattern: String): Boolean {
        if (!pattern.contains('%') && !pattern.contains('_')) return value.contains(pattern)
        val regex = Regex("^" + pattern.split('%').joinToString(".*") { part ->
            part.split('_').joinToString(".") { Regex.escape(it) }
        } + "$")
        return regex.matches(value)
    }

    private companion object {

        const val PERCENTILE_PREFIX = "percentile_"

        /**
         * Fields of the timers containing durations, beside the percentiles.
         */
        val TIMER_DURATION_FIELDS = setOf("sum", "mean", "max")

        /**
         * Unit of the timer values when the records do not specify any.
         */
        val DEFAULT_TIMER_UNIT = TimeUnit.MILLISECONDS
    }
}
