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

import assertk.all
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.hasSize
import assertk.assertions.index
import assertk.assertions.isInstanceOf
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.prop
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Property
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import io.qalipsis.api.report.EventMetadataProvider
import io.qalipsis.api.report.MeterMetadataProvider
import io.qalipsis.plugins.elasticsearch.monitoring.events.ElasticsearchEventDataProvider
import io.qalipsis.plugins.elasticsearch.monitoring.events.ElasticsearchEventDataProviderConfiguration
import io.qalipsis.plugins.elasticsearch.monitoring.meters.ElasticsearchMeterDataProvider
import io.qalipsis.plugins.elasticsearch.monitoring.meters.ElasticsearchMeterDataProviderConfiguration
import jakarta.inject.Inject
import java.time.Duration
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/**
 * Tests to verify the automatic configuration of the Elasticsearch data providers.
 */
internal class ElasticsearchDataProviderConfigurationIntegrationTest {

    @Nested
    @MicronautTest(environments = ["elasticsearch", "head"], startApplication = false, transactional = false)
    inner class WithoutProvider {

        @Inject
        private lateinit var applicationContext: ApplicationContext

        @Test
        @Timeout(20)
        fun `given the default configuration when starting then no provider is created`() {
            assertThat(applicationContext.getBeansOfType(ElasticsearchEventDataProviderConfiguration::class.java)).isEmpty()
            assertThat(applicationContext.getBeansOfType(ElasticsearchMeterDataProviderConfiguration::class.java)).isEmpty()
            assertThat(applicationContext.getBeansOfType(AbstractElasticsearchDataProvider::class.java)).isEmpty()
            assertThat(applicationContext.getBeansOfType(ElasticsearchTimeSeriesDataProvider::class.java)).isEmpty()
        }
    }

    @Nested
    @MicronautTest(environments = ["elasticsearch", "head"], startApplication = false, transactional = false)
    @Property(name = "events.provider.elasticsearch.enabled", value = "true")
    @Property(name = "events.provider.elasticsearch.urls", value = "http://localhost:9200,http://localhost:9201")
    @Property(name = "events.provider.elasticsearch.index-prefix", value = "the-events")
    @Property(name = "events.provider.elasticsearch.query-timeout", value = "PT5S")
    @Property(name = "meters.provider.elasticsearch.enabled", value = "true")
    @Property(name = "meters.provider.elasticsearch.username", value = "the-user")
    @Property(name = "meters.provider.elasticsearch.password", value = "the-password")
    @Property(name = "meters.provider.elasticsearch.max-records", value = "500")
    inner class WithProviders {

        @Inject
        private lateinit var applicationContext: ApplicationContext

        @Test
        @Timeout(20)
        fun `given the providers are enabled when starting then all the providers are created`() {
            assertThat(applicationContext.getBeansOfType(EventMetadataProvider::class.java).toList()).all {
                hasSize(1)
                index(0).isInstanceOf(ElasticsearchEventDataProvider::class)
            }
            assertThat(applicationContext.getBeansOfType(MeterMetadataProvider::class.java).toList()).all {
                hasSize(1)
                index(0).isInstanceOf(ElasticsearchMeterDataProvider::class)
            }
            assertThat(applicationContext.getBeansOfType(ElasticsearchTimeSeriesDataProvider::class.java)).hasSize(1)

            assertThat(applicationContext.getBean(ElasticsearchEventDataProviderConfiguration::class.java)).all {
                prop(ElasticsearchEventDataProviderConfiguration::urls).containsExactly("http://localhost:9200", "http://localhost:9201")
                prop(ElasticsearchEventDataProviderConfiguration::indexPrefix).isEqualTo("the-events")
                prop(ElasticsearchEventDataProviderConfiguration::pathPrefix).isEqualTo("/")
                prop(ElasticsearchEventDataProviderConfiguration::queryTimeout).isEqualTo(Duration.ofSeconds(5))
                prop(ElasticsearchEventDataProviderConfiguration::maxRecords).isEqualTo(10000)
            }
            assertThat(applicationContext.getBean(ElasticsearchMeterDataProviderConfiguration::class.java)).all {
                prop(ElasticsearchMeterDataProviderConfiguration::urls).containsExactly("http://localhost:9200")
                prop(ElasticsearchMeterDataProviderConfiguration::indexPrefix).isEqualTo("qalipsis-meters")
                prop(ElasticsearchMeterDataProviderConfiguration::username).isEqualTo("the-user")
                prop(ElasticsearchMeterDataProviderConfiguration::password).isEqualTo("the-password")
                prop(ElasticsearchMeterDataProviderConfiguration::queryTimeout).isEqualTo(Duration.ofSeconds(20))
                prop(ElasticsearchMeterDataProviderConfiguration::maxRecords).isEqualTo(500)
            }
        }
    }
}
