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

import io.micronaut.context.annotation.ConfigurationProperties
import io.micronaut.context.annotation.Requires
import io.micronaut.core.bind.annotation.Bindable
import io.micronaut.core.util.StringUtils
import java.time.Duration
import jakarta.validation.constraints.NotBlank

/**
 * Configuration of the read path of the events or meters stored in Graphite, using the HTTP API of Graphite-web
 * (which generally listens on another port than the plaintext or pickle ingestion of Carbon).
 *
 * @property url root URL of the Graphite-web HTTP API, e.g. `http://localhost:8080`
 * @property prefix prefix of the metric paths, identical to the one configured for the export
 * @property username user name for the basic authentication, if required
 * @property password password for the basic authentication, if required
 * @property queryTimeout maximal duration of the execution of a single query, beyond which its result is ignored
 */
internal interface GraphiteDataProviderConfiguration {

    val url: String

    val prefix: String

    val username: String?

    val password: String?

    val queryTimeout: Duration
}

/**
 * Configuration of the read path of the events stored in Graphite.
 */
@Requires(property = "events.provider.graphite.enabled", value = StringUtils.TRUE, defaultValue = StringUtils.FALSE)
@ConfigurationProperties("events.provider.graphite")
internal interface GraphiteEventDataProviderConfiguration : GraphiteDataProviderConfiguration {

    @get:Bindable(defaultValue = "http://localhost:8080")
    @get:NotBlank
    override val url: String

    @get:Bindable(defaultValue = "qalipsis.")
    @get:NotBlank
    override val prefix: String

    override val username: String?

    override val password: String?

    @get:Bindable(defaultValue = "PT20S")
    override val queryTimeout: Duration
}

/**
 * Configuration of the read path of the meters stored in Graphite.
 *
 * @property campaignMetersLookback period before now, in which the meters of campaigns are searched for the
 * execution reports, since Graphite cannot select data by campaign without a time range
 */
@Requires(property = "meters.provider.graphite.enabled", value = StringUtils.TRUE, defaultValue = StringUtils.FALSE)
@ConfigurationProperties("meters.provider.graphite")
internal interface GraphiteMeterDataProviderConfiguration : GraphiteDataProviderConfiguration {

    @get:Bindable(defaultValue = "http://localhost:8080")
    @get:NotBlank
    override val url: String

    @get:Bindable(defaultValue = "qalipsis.")
    @get:NotBlank
    override val prefix: String

    override val username: String?

    override val password: String?

    @get:Bindable(defaultValue = "PT20S")
    override val queryTimeout: Duration

    @get:Bindable(defaultValue = "P7D")
    val campaignMetersLookback: Duration
}
