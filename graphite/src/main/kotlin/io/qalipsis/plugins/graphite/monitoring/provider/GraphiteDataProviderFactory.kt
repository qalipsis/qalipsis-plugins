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

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import jakarta.inject.Named
import jakarta.inject.Singleton

/**
 * Factory of the clients of the Graphite HTTP API for the read path, one for the events and one for the meters,
 * since they might be stored in different Graphite instances.
 *
 * @author Eric Jessé
 */
@Factory
@Requires(env = ["standalone", "head"])
internal class GraphiteDataProviderFactory {

    @Singleton
    @Named(EVENTS_CLIENT)
    @Requires(beans = [GraphiteEventDataProviderConfiguration::class])
    @Bean(preDestroy = "close")
    fun eventsClient(configuration: GraphiteEventDataProviderConfiguration) = buildClient(configuration)

    @Singleton
    @Named(METERS_CLIENT)
    @Requires(beans = [GraphiteMeterDataProviderConfiguration::class])
    @Bean(preDestroy = "close")
    fun metersClient(configuration: GraphiteMeterDataProviderConfiguration) = buildClient(configuration)

    private fun buildClient(configuration: GraphiteDataProviderConfiguration) = GraphiteHttpApiClient(
        url = configuration.url,
        username = configuration.username,
        password = configuration.password,
        httpClient = HttpClient(CIO) {
            engine { requestTimeout = configuration.queryTimeout.toMillis() }
        }
    )

    companion object {

        const val EVENTS_CLIENT = "graphite-events-data-provider"

        const val METERS_CLIENT = "graphite-meters-data-provider"
    }
}
