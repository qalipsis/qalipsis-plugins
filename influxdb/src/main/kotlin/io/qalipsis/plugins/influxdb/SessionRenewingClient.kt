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

package io.qalipsis.plugins.influxdb

import com.influxdb.client.kotlin.InfluxDBClientKotlin
import com.influxdb.exceptions.UnauthorizedException
import io.qalipsis.api.logging.LoggerHelper.logger

/**
 * Holder of an [InfluxDBClientKotlin] authenticated with a session (username and password).
 *
 * The client opens the session once and never renews it: the session is lost when it expires or when InfluxDB
 * restarts. An operation refused as unauthorized then renews the client, hence the session, and is retried once.
 *
 * @author Eric Jessé
 */
internal class SessionRenewingClient(private val clientFactory: () -> InfluxDBClientKotlin) : AutoCloseable {

    @Volatile
    private var client: InfluxDBClientKotlin = clientFactory()

    /**
     * Executes the [operation] with the current client, renewing the session and retrying once when refused.
     */
    suspend fun <T> execute(operation: suspend (InfluxDBClientKotlin) -> T): T {
        val currentClient = client
        return try {
            operation(currentClient)
        } catch (e: UnauthorizedException) {
            log.warn { "The operation was refused as unauthorized, renewing the session before retrying: ${e.message}" }
            operation(renewClient(currentClient))
        }
    }

    /**
     * Replaces the client [refusedClient] by a new one, unless it was already replaced by a concurrent operation.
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
    }
}
