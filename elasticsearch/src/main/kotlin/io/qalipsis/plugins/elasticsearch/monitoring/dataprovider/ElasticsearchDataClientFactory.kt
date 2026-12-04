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

package io.qalipsis.plugins.elasticsearch.monitoring.dataprovider

import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.qalipsis.plugins.elasticsearch.monitoring.events.ElasticsearchEventDataProviderConfiguration
import io.qalipsis.plugins.elasticsearch.monitoring.meters.ElasticsearchMeterDataProviderConfiguration
import jakarta.inject.Named
import jakarta.inject.Singleton
import org.apache.http.HttpHost
import org.apache.http.auth.AuthScope
import org.apache.http.auth.UsernamePasswordCredentials
import org.apache.http.impl.client.BasicCredentialsProvider
import org.elasticsearch.client.RestClient

/**
 * Factory of the [ElasticsearchDataClient]s of the events and meters data providers.
 *
 * @author Eric Jessé
 */
@Factory
@Requires(env = ["standalone", "head"])
internal class ElasticsearchDataClientFactory {

    @Singleton
    @Named(EVENTS_DATA_CLIENT)
    @Requires(beans = [ElasticsearchEventDataProviderConfiguration::class])
    @Bean(preDestroy = "close")
    fun eventsDataClient(configuration: ElasticsearchEventDataProviderConfiguration) =
        ElasticsearchDataClient(buildRestClient(configuration), configuration)

    @Singleton
    @Named(METERS_DATA_CLIENT)
    @Requires(beans = [ElasticsearchMeterDataProviderConfiguration::class])
    @Bean(preDestroy = "close")
    fun metersDataClient(configuration: ElasticsearchMeterDataProviderConfiguration) =
        ElasticsearchDataClient(buildRestClient(configuration), configuration)

    /**
     * Builds the low-level client, with the optional basic authentication and proxy.
     */
    private fun buildRestClient(configuration: ElasticsearchDataProviderConfiguration): RestClient {
        val builder = RestClient.builder(*configuration.urls.map(HttpHost::create).toTypedArray())
        configuration.pathPrefix.trim().takeUnless { it.isEmpty() || it == ROOT_PATH }?.let(builder::setPathPrefix)
        builder.setHttpClientConfigCallback { asyncBuilder ->
            if (!configuration.username.isNullOrBlank() && !configuration.password.isNullOrBlank()) {
                asyncBuilder.setDefaultCredentialsProvider(BasicCredentialsProvider().apply {
                    setCredentials(AuthScope.ANY, UsernamePasswordCredentials(configuration.username, configuration.password))
                })
            }
            configuration.proxy?.takeUnless(String::isBlank)?.let { asyncBuilder.setProxy(HttpHost.create(it)) }
            asyncBuilder
        }
        return builder.build()
    }

    companion object {

        const val EVENTS_DATA_CLIENT = "elasticsearch-events-data-provider"

        const val METERS_DATA_CLIENT = "elasticsearch-meters-data-provider"

        private const val ROOT_PATH = "/"
    }
}
