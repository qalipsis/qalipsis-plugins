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

import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.qalipsis.plugins.influxdb.dataprovider.events.InfluxDbEventDataProviderConfiguration
import io.qalipsis.plugins.influxdb.dataprovider.meters.InfluxDbMeterDataProviderConfiguration
import jakarta.inject.Named
import jakarta.inject.Singleton

/**
 * Factory of the [InfluxDbQueryRunner]s used by the data providers, one per enabled type of data.
 *
 * @author Eric Jessé
 */
@Factory
@Requires(env = ["standalone", "head"])
internal class InfluxDbQueryRunnerFactory {

    @Singleton
    @Named(EVENTS_QUERY_RUNNER)
    @Bean(preDestroy = "close")
    @Requires(beans = [InfluxDbEventDataProviderConfiguration::class])
    fun eventsQueryRunner(configuration: InfluxDbEventDataProviderConfiguration) = InfluxDbQueryRunner(configuration)

    @Singleton
    @Named(METERS_QUERY_RUNNER)
    @Bean(preDestroy = "close")
    @Requires(beans = [InfluxDbMeterDataProviderConfiguration::class])
    fun metersQueryRunner(configuration: InfluxDbMeterDataProviderConfiguration) = InfluxDbQueryRunner(configuration)

    companion object {

        const val EVENTS_QUERY_RUNNER = "influxdb-events-query-runner"

        const val METERS_QUERY_RUNNER = "influxdb-meters-query-runner"
    }
}
