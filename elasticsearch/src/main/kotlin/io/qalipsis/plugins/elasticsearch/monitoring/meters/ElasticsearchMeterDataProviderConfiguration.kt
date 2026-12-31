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

package io.qalipsis.plugins.elasticsearch.monitoring.meters

import io.micronaut.context.annotation.ConfigurationProperties
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Nullable
import io.micronaut.core.bind.annotation.Bindable
import io.micronaut.core.util.StringUtils
import io.qalipsis.api.constraints.PositiveDuration
import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.ElasticsearchDataProviderConfiguration
import java.time.Duration
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.Positive

/**
 * Configuration of [ElasticsearchMeterDataProvider], reading the meters written by [ElasticsearchMeasurementPublisher].
 *
 * @author Eric Jessé
 */
@Requires(property = ElasticsearchMeterDataProviderConfiguration.ENABLED, value = StringUtils.TRUE, defaultValue = StringUtils.FALSE)
@ConfigurationProperties(ElasticsearchMeterDataProviderConfiguration.PREFIX)
internal interface ElasticsearchMeterDataProviderConfiguration : ElasticsearchDataProviderConfiguration {

    @get:Bindable(defaultValue = "http://localhost:9200")
    @get:NotEmpty
    override val urls: List<@NotBlank String>

    @get:Bindable(defaultValue = "/")
    @get:NotBlank
    override val pathPrefix: String

    @get:Bindable(defaultValue = "qalipsis-meters")
    @get:NotBlank
    override val indexPrefix: String

    @get:Nullable
    override val username: String?

    @get:Nullable
    override val password: String?

    @get:Nullable
    override val proxy: String?

    @get:Bindable(defaultValue = "PT20S")
    @get:PositiveDuration
    override val queryTimeout: Duration

    @get:Bindable(defaultValue = "10000")
    @get:Positive
    @get:Max(10000)
    override val maxRecords: Int

    companion object {

        const val PREFIX = "meters.provider.elasticsearch"

        const val ENABLED = "$PREFIX.enabled"
    }
}
