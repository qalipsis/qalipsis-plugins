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

package io.qalipsis.plugins.influxdb.dataprovider.events

import io.micronaut.context.annotation.ConfigurationProperties
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Nullable
import io.micronaut.core.bind.annotation.Bindable
import io.micronaut.core.util.StringUtils
import io.qalipsis.plugins.influxdb.dataprovider.InfluxDbDataProviderConfiguration
import java.time.Duration
import jakarta.validation.constraints.NotBlank

/**
 * Configuration of [InfluxDbEventDataProvider], enabled with `events.provider.influxdb.enabled=true`.
 *
 * @author Eric Jessé
 */
@Requires(property = "events.provider.influxdb.enabled", value = StringUtils.TRUE, defaultValue = StringUtils.FALSE)
@ConfigurationProperties("events.provider.influxdb")
internal interface InfluxDbEventDataProviderConfiguration : InfluxDbDataProviderConfiguration {

    @get:Bindable(defaultValue = "http://localhost:8086")
    @get:NotBlank
    override val url: String

    @get:Bindable(defaultValue = "qalipsis")
    @get:NotBlank
    override val org: String

    @get:Bindable(defaultValue = "qalipsis-event")
    @get:NotBlank
    override val bucket: String

    @get:Nullable
    override val username: String?

    @get:Nullable
    override val password: String?

    @get:Nullable
    override val token: String?

    @get:Bindable(defaultValue = "PT20S")
    override val queryTimeout: Duration
}
