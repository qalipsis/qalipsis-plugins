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

import assertk.all
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Property
import io.micronaut.core.util.StringUtils
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import io.qalipsis.api.report.EventMetadataProvider
import io.qalipsis.api.report.MeterMetadataProvider
import io.qalipsis.plugins.influxdb.dataprovider.events.InfluxDbEventDataProvider
import io.qalipsis.plugins.influxdb.dataprovider.events.InfluxDbEventDataProviderConfiguration
import io.qalipsis.plugins.influxdb.dataprovider.meters.InfluxDbMeterDataProvider
import io.qalipsis.plugins.influxdb.dataprovider.meters.InfluxDbMeterDataProviderConfiguration
import jakarta.inject.Inject
import java.time.Duration
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/**
 * Verifies the activation of the InfluxDB data providers by configuration.
 *
 * @author Eric Jessé
 */
internal class InfluxDbDataProviderConfigurationIntegrationTest {

    @Nested
    @MicronautTest(environments = ["head"], startApplication = false, propertySources = ["classpath:application-influxdb.yml"])
    inner class WithoutProvider {

        @Inject
        private lateinit var applicationContext: ApplicationContext

        @Test
        @Timeout(20)
        fun `given the default configuration when starting then no provider is created`() {
            assertThat(applicationContext.getBeansOfType(InfluxDbEventDataProviderConfiguration::class.java)).isEmpty()
            assertThat(applicationContext.getBeansOfType(InfluxDbMeterDataProviderConfiguration::class.java)).isEmpty()
            assertThat(applicationContext.getBeansOfType(InfluxDbQueryRunner::class.java)).isEmpty()
            assertThat(applicationContext.getBeansOfType(AbstractInfluxDbDataProvider::class.java)).isEmpty()
            assertThat(applicationContext.getBeansOfType(InfluxDbTimeSeriesDataProvider::class.java)).isEmpty()
        }
    }

    @Nested
    @MicronautTest(environments = ["head"], startApplication = false, propertySources = ["classpath:application-influxdb.yml"])
    @Property(name = "events.provider.influxdb.enabled", value = StringUtils.TRUE)
    @Property(name = "events.provider.influxdb.token", value = "my-token")
    inner class WithEventsProvider {

        @Inject
        private lateinit var applicationContext: ApplicationContext

        @Test
        @Timeout(20)
        fun `given the events provider enabled when starting then the events provider and the time-series provider are created`() {
            assertThat(applicationContext.getBeansOfType(EventMetadataProvider::class.java)).all {
                hasSize(1)
                transform { it.first() }.isInstanceOf(InfluxDbEventDataProvider::class)
            }
            assertThat(applicationContext.getBeansOfType(MeterMetadataProvider::class.java)).isEmpty()
            assertThat(applicationContext.getBeansOfType(InfluxDbTimeSeriesDataProvider::class.java)).hasSize(1)
            assertThat(applicationContext.getBean(InfluxDbEventDataProviderConfiguration::class.java)).all {
                prop(InfluxDbEventDataProviderConfiguration::url).isEqualTo("http://localhost:8086")
                prop(InfluxDbEventDataProviderConfiguration::org).isEqualTo("qalipsis")
                prop(InfluxDbEventDataProviderConfiguration::bucket).isEqualTo("qalipsis-event")
                prop(InfluxDbEventDataProviderConfiguration::token).isEqualTo("my-token")
                prop(InfluxDbEventDataProviderConfiguration::queryTimeout).isEqualTo(Duration.ofSeconds(20))
            }
        }
    }

    @Nested
    @MicronautTest(environments = ["head"], startApplication = false, propertySources = ["classpath:application-influxdb.yml"])
    @Property(name = "meters.provider.influxdb.enabled", value = StringUtils.TRUE)
    @Property(name = "meters.provider.influxdb.bucket", value = "my-meters")
    @Property(name = "meters.provider.influxdb.username", value = "my-user")
    @Property(name = "meters.provider.influxdb.password", value = "my-password")
    inner class WithMetersProvider {

        @Inject
        private lateinit var applicationContext: ApplicationContext

        @Test
        @Timeout(20)
        fun `given the meters provider enabled when starting then the meters provider and the time-series provider are created`() {
            assertThat(applicationContext.getBeansOfType(MeterMetadataProvider::class.java)).all {
                hasSize(1)
                transform { it.first() }.isInstanceOf(InfluxDbMeterDataProvider::class)
            }
            assertThat(applicationContext.getBeansOfType(EventMetadataProvider::class.java)).isEmpty()
            assertThat(applicationContext.getBeansOfType(InfluxDbTimeSeriesDataProvider::class.java)).hasSize(1)
            assertThat(applicationContext.getBean(InfluxDbMeterDataProviderConfiguration::class.java)).all {
                prop(InfluxDbMeterDataProviderConfiguration::bucket).isEqualTo("my-meters")
                prop(InfluxDbMeterDataProviderConfiguration::prefix).isEqualTo("qalipsis.")
            }
        }
    }
}
