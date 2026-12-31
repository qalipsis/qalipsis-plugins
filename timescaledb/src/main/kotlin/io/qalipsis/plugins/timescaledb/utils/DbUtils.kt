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

package io.qalipsis.plugins.timescaledb.utils

import io.qalipsis.plugins.timescaledb.dataprovider.DataProviderConfiguration
import io.r2dbc.pool.ConnectionPool
import io.r2dbc.pool.ConnectionPoolConfiguration
import io.r2dbc.postgresql.PostgresqlConnectionConfiguration
import io.r2dbc.postgresql.PostgresqlConnectionFactory
import io.r2dbc.spi.Connection
import io.r2dbc.spi.ValidationDepth
import kotlinx.coroutines.reactive.awaitFirst
import reactor.core.publisher.Flux

internal object DbUtils {

    /**
     * Verifies whether the underlying database server is TimescaleDB.
     *
     * The verification is made by checking the existence of the TimescaleDB function create_hypertable.
     */
    fun isDbTimescale(connectionPool: ConnectionPool): Boolean {
        return Flux.usingWhen(
            connectionPool.create(),
            { connection ->
                Flux.from(
                    connection
                        .createStatement("select count(*) > 0 as \"isTimescale\" from pg_proc where proname = 'create_hypertable'")
                        .execute()
                ).flatMap { result ->
                    result.map { row, _ -> row.get("isTimescale") as Boolean? == true }
                }
            },
            Connection::close
        ).blockFirst() ?: false
    }

    /**
     * Creates a new pool of R2DBC connections for the provided configuration.
     */
    fun createConnectionPool(configuration: DataProviderConfiguration): ConnectionPool {
        val connectionFactory = PostgresqlConnectionFactory(
            PostgresqlConnectionConfiguration.builder()
                .host(configuration.host)
                .port(configuration.port)
                .username(configuration.username)
                .password(configuration.password)
                .database(configuration.database)
                .schema(configuration.schema)
                .also { builder ->
                    if (configuration.enableSsl) {
                        builder.enableSsl()
                            .sslMode(configuration.sslMode)
                        configuration.sslRootCert?.let { builder.sslRootCert(it) }
                        configuration.sslCert?.let { builder.sslCert(it) }
                        configuration.sslKey?.let { builder.sslKey(it) }
                    }
                }
                .applicationName("qalipsis-timescaledb")
                .build()
        )

        val poolConfiguration = ConnectionPoolConfiguration.builder(connectionFactory)
            .initialSize(configuration.minSize)
            .maxSize(configuration.maxSize)
            .maxIdleTime(configuration.maxIdleTime)
            .maxLifeTime(configuration.maxLifeTime)
            .backgroundEvictionInterval(configuration.backgroundEvictionInterval)
            .validationQuery(configuration.validationQuery)
            .validationDepth(ValidationDepth.REMOTE) // Needed so the validation really hits the DB.
            .maxValidationTime(configuration.maxValidationTime)
            .build()

        return ConnectionPool(poolConfiguration)
    }


    /**
     * Fetches the space used by a tenant in a table, in bytes: the share of the tenant in the rows of the table, applied
     * to the size of the table and of its chunks when it is a hypertable.
     *
     * Counting the rows reads the whole table, which takes minutes on large tables: above [EXACT_COUNT_MAX_ROWS], the
     * numbers of rows are the estimates of the query planner.
     */
    suspend fun fetchStorage(
        connectionPool: ConnectionPool, tenant: String, schema: String, databaseTable: String
    ): Long {
        val table = "$schema.$databaseTable"
        val totalSize = fetchLong(
            connectionPool,
            """SELECT COALESCE(SUM(pg_total_relation_size(c.oid)), 0) FROM pg_class c
                WHERE c.oid = '$table'::regclass OR c.oid IN (SELECT inhrelid FROM pg_inherits WHERE inhparent = '$table'::regclass)"""
        )
        val estimatedRows = estimateRows(connectionPool, "SELECT 1 FROM $table")
        val (totalRows, tenantRows) = if (estimatedRows > EXACT_COUNT_MAX_ROWS) {
            estimatedRows to estimateRows(connectionPool, "SELECT 1 FROM $table WHERE tenant = ${quoteLiteral(tenant)}")
        } else {
            fetchLong(connectionPool, "SELECT COUNT(*) FROM $table") to
                    fetchLong(connectionPool, "SELECT COUNT(*) FROM $table WHERE tenant = $1", tenant)
        }
        return if (totalRows == 0L) 0 else totalSize * tenantRows.coerceAtMost(totalRows) / totalRows
    }

    /**
     * Returns the number of rows the query planner expects for [query], from the statistics of the tables.
     */
    private suspend fun estimateRows(connectionPool: ConnectionPool, query: String): Long {
        val plan = Flux.usingWhen(
            connectionPool.create(),
            { connection ->
                Flux.from(connection.createStatement("EXPLAIN (FORMAT JSON) $query").execute())
                    .flatMap { result -> result.map { row, _ -> row.get(0, String::class.java).orEmpty() } }
            },
            Connection::close
        ).awaitFirst()
        return PLAN_ROWS.find(plan)?.groupValues?.get(1)?.toLong() ?: 0
    }

    private suspend fun fetchLong(connectionPool: ConnectionPool, query: String, vararg parameters: Any): Long =
        Flux.usingWhen(
            connectionPool.create(),
            { connection ->
                Flux.from(
                    connection.createStatement(query)
                        .also { statement -> parameters.forEachIndexed { index, value -> statement.bind(index, value) } }
                        .execute()
                ).flatMap { result -> result.map { row, _ -> (row.get(0) as Number).toLong() } }
            },
            Connection::close
        ).awaitFirst()

    /**
     * EXPLAIN does not accept bound parameters: the value is inlined as an escaped SQL literal.
     */
    private fun quoteLiteral(value: String) = "'${value.replace("'", "''")}'"

    /**
     * Number of rows above which the rows are estimated instead of counted.
     */
    const val EXACT_COUNT_MAX_ROWS = 100_000L

    /**
     * Number of rows of the top node of a JSON query plan, the first one in the document.
     */
    private val PLAN_ROWS = Regex("\"Plan Rows\":\\s*(\\d+)")
}