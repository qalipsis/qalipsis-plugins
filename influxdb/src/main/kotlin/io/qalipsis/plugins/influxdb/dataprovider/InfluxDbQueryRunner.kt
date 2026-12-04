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

import com.influxdb.client.InfluxDBClientOptions
import com.influxdb.client.kotlin.InfluxDBClientKotlin
import com.influxdb.client.kotlin.InfluxDBClientKotlinFactory
import com.influxdb.exceptions.UnauthorizedException
import com.influxdb.query.FluxRecord
import io.qalipsis.api.logging.LoggerHelper.logger
import java.time.Duration
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol

/**
 * Executor of Flux queries on a bucket of InfluxDB, applying a timeout to each query.
 *
 * The records are received through a channel fed by the HTTP client, so that no coroutine thread is blocked
 * while the query is running; the query is cancelled when the timeout is reached.
 *
 * At most [maxConcurrentQueries] queries are sent at the same time to InfluxDB: the other ones wait for their turn
 * before being sent, and the waiting time does not count in the timeout of the query. A query cancelled while waiting
 * is then never sent.
 *
 * When the authentication relies on a session (username and password), the session is opened once by the client
 * and never renewed: it is lost when it expires or when InfluxDB restarts. A query refused as unauthorized
 * then renews the client, hence the session, and is retried once.
 *
 * @property bucket name of the bucket to query
 *
 * @author Eric Jessé
 */
internal class InfluxDbQueryRunner(
    private val clientFactory: () -> InfluxDBClientKotlin,
    private val org: String,
    val bucket: String,
    private val queryTimeout: Duration,
    private val renewOnUnauthorized: Boolean,
    maxConcurrentQueries: Int = MAX_CONCURRENT_QUERIES
) : AutoCloseable {

    constructor(configuration: InfluxDbDataProviderConfiguration) : this(
        clientFactory = { createClient(configuration) },
        org = configuration.org,
        bucket = configuration.bucket,
        queryTimeout = configuration.queryTimeout,
        renewOnUnauthorized = configuration.token.isNullOrBlank()
    )

    @Volatile
    private var client: InfluxDBClientKotlin = clientFactory()

    private val concurrentQueries = Semaphore(maxConcurrentQueries)

    /**
     * Executes the Flux [query] and returns all its records.
     */
    suspend fun execute(query: String): List<FluxRecord> = concurrentQueries.withPermit { executeWithTimeout(query) }

    private suspend fun executeWithTimeout(query: String): List<FluxRecord> = withTimeout(queryTimeout.toMillis()) {
        log.debug { "Executing the Flux query:\n$query" }
        val currentClient = client
        val records = try {
            execute(currentClient, query)
        } catch (e: UnauthorizedException) {
            if (!renewOnUnauthorized) throw e
            log.warn { "The query was refused as unauthorized, renewing the session before retrying: ${e.message}" }
            execute(renewClient(currentClient), query)
        }
        log.debug { "Received ${records.size} records" }
        records
    }

    private suspend fun execute(client: InfluxDBClientKotlin, query: String): List<FluxRecord> {
        val records = mutableListOf<FluxRecord>()
        client.getQueryKotlinApi().query(query, org).consumeEach { records += it }
        return records
    }

    /**
     * Replaces the client [refusedClient] by a new one, unless it was already replaced by a concurrent query.
     */
    private fun renewClient(refusedClient: InfluxDBClientKotlin): InfluxDBClientKotlin = synchronized(this) {
        if (client === refusedClient) {
            client = clientFactory()
            refusedClient.close()
        }
        client
    }

    override fun close() = client.close()

    private companion object {

        val log = logger()

        /**
         * Maximal number of queries sent at the same time by a runner, which is the default limit of the HTTP client
         * per host.
         */
        const val MAX_CONCURRENT_QUERIES = 5

        fun createClient(configuration: InfluxDbDataProviderConfiguration): InfluxDBClientKotlin {
            // The default read timeout of the HTTP client (10 seconds) would otherwise prevail over the query timeout.
            // The concurrency is limited by the runner before sending the queries, the HTTP client should not queue them.
            val dispatcher = Dispatcher().apply { maxRequestsPerHost = maxRequests }
            val httpClient = OkHttpClient.Builder()
                .dispatcher(dispatcher)
                .protocols(listOf(Protocol.HTTP_1_1))
                .readTimeout(configuration.queryTimeout)
                .writeTimeout(configuration.queryTimeout)
            val options = InfluxDBClientOptions.builder()
                .url(configuration.url)
                .org(configuration.org)
                .bucket(configuration.bucket)
                .okHttpClient(httpClient)
            if (configuration.token.isNullOrBlank()) {
                options.authenticate(configuration.username.orEmpty(), configuration.password.orEmpty().toCharArray())
            } else {
                options.authenticateToken(configuration.token!!.toCharArray())
            }
            return InfluxDBClientKotlinFactory.create(options.build())
        }
    }
}
