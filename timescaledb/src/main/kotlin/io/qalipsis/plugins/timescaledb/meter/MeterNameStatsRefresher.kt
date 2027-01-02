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

import io.micronaut.context.annotation.Requirements
import io.micronaut.context.annotation.Requires
import io.micronaut.scheduling.annotation.Scheduled
import io.qalipsis.api.logging.LoggerHelper.logger
import io.r2dbc.pool.ConnectionPool
import io.r2dbc.spi.Connection
import jakarta.inject.Named
import jakarta.inject.Singleton
import kotlinx.coroutines.reactor.awaitSingleOrNull
import kotlinx.coroutines.runBlocking
import reactor.core.publisher.Flux

/**
 * Periodically refreshes the [MeterNameStatsRepository] cache, processing the oldest chunk of entries first.
 * For each (tenant, name) pair it computes the set of non-null field names and the distinct tag keys/values
 * observed in the `meters` table, then upserts them into `meter_name_stats`.
 *
 * @author Eric Jessé
 */
@Singleton
@Requirements(
    Requires(env = ["standalone", "head"]),
    Requires(beans = [TimescaledbMeterDataProviderConfiguration::class]),
    Requires(property = "meters.provider.timescaledb.metadata.enabled", notEquals = "false")
)
internal class MeterNameStatsRefresher(
    @Named("meter-data-provider") private val connectionPool: ConnectionPool,
    configuration: TimescaledbMeterDataProviderConfiguration,
    private val statsRepository: MeterNameStatsRepository,
    private val metadataConfiguration: TimescaledbMeterMetadataConfiguration,
) {

    private val databaseSchema: String = configuration.schema

    @Scheduled(
        fixedDelay = "\${meters.provider.timescaledb.metadata.refresh-delay:PT5M}",
        initialDelay = "\${meters.provider.timescaledb.metadata.initial-delay:PT1M}"
    )
    fun refresh() {
        runBlocking {
            try {
                val entries = statsRepository.findEntriesRequiringRefresh(
                    metadataConfiguration.chunkSize,
                    metadataConfiguration.minAge
                )
                log.debug { "Refreshing meter name stats for ${entries.size} entries" }
                entries.forEach { (tenant, name) ->
                    try {
                        val fields = computeNonNullFields(tenant, name)
                        val tags = computeDistinctTags(tenant, name)
                        statsRepository.upsert(tenant, name, fields, tags)
                    } catch (e: Exception) {
                        log.warn(e) { "Failed to refresh stats for meter '$name' of tenant '$tenant'" }
                    }
                }
            } catch (e: Exception) {
                log.error(e) { "Failed to refresh meter name stats" }
            }
        }
    }

    /**
     * Returns the set of field names that have at least one non-null value for the given meter.
     * Includes direct SQL columns (count, value, sum, mean, max) and all keys found in the `other`
     * JSONB column (e.g. active_tasks, duration_nano, percentile_99.9).
     */
    private suspend fun computeNonNullFields(tenant: String, name: String): Set<String> {
        val sql = """
            WITH meter_rows AS (
                SELECT count, value, sum, mean, max, other
                FROM ${databaseSchema}.meters
                WHERE tenant = $1 AND name = $2
            )
            SELECT field_name FROM (
                SELECT 'count'::text AS field_name WHERE EXISTS (SELECT 1 FROM meter_rows WHERE count IS NOT NULL)
                UNION ALL
                SELECT 'value'::text WHERE EXISTS (SELECT 1 FROM meter_rows WHERE value IS NOT NULL)
                UNION ALL
                SELECT 'sum'::text WHERE EXISTS (SELECT 1 FROM meter_rows WHERE sum IS NOT NULL)
                UNION ALL
                SELECT 'mean'::text WHERE EXISTS (SELECT 1 FROM meter_rows WHERE mean IS NOT NULL)
                UNION ALL
                SELECT 'max'::text WHERE EXISTS (SELECT 1 FROM meter_rows WHERE max IS NOT NULL)
                UNION ALL
                SELECT DISTINCT key AS field_name
                FROM meter_rows, jsonb_each_text(other) AS kv(key, val)
                WHERE val IS NOT NULL
            ) AS all_fields
        """.trimIndent()
        return Flux.usingWhen(
            connectionPool.create(),
            { connection ->
                Flux.from(
                    connection.createStatement(sql)
                        .bind("$1", tenant)
                        .bind("$2", name)
                        .execute()
                ).flatMap { result ->
                    result.map { row, _ ->
                        row.get("field_name", String::class.java)
                    }
                }
            },
            Connection::close
        ).collectList().awaitSingleOrNull()?.filterNotNull()?.toSet().orEmpty()
    }

    /**
     * Returns the distinct tag keys and their values for the given meter, excluding internal tags.
     */
    private suspend fun computeDistinctTags(tenant: String, name: String): Map<String, List<String>> {
        val sql = """
            SELECT tags.key, STRING_AGG(DISTINCT tags.value, ',' ORDER BY tags.value) AS values
            FROM ${databaseSchema}.meters, lateral jsonb_each_text(tags) AS tags
            WHERE tenant = $1 AND name = $2
              AND tags.key <> ALL (array['dag', 'scope', 'source', 'step', 'previous-step'])
              AND tags.value <> ''
            GROUP BY tags.key
            ORDER BY tags.key
        """.trimIndent()
        return Flux.usingWhen(
            connectionPool.create(),
            { connection ->
                Flux.from(
                    connection.createStatement(sql)
                        .bind("$1", tenant)
                        .bind("$2", name)
                        .execute()
                ).flatMap { result ->
                    // Reactive streams do not support null values: the rows without key are filtered out afterwards.
                    result.map { row, _ ->
                        row.get("key", String::class.java).orEmpty() to row.get("values", String::class.java)?.split(',').orEmpty()
                    }
                }.filter { (key, _) -> key.isNotEmpty() }
            },
            Connection::close
        ).collectList().awaitSingleOrNull()?.toMap().orEmpty()
    }

    private companion object {
        val log = logger()
    }
}
