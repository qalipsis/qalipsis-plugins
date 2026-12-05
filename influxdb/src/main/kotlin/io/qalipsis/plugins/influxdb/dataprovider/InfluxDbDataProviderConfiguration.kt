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

import java.time.Duration

/**
 * Configuration of the connection to InfluxDB to read the time-series data.
 *
 * @property url URL of the InfluxDB instance
 * @property org name of the organization owning the bucket
 * @property bucket name of the bucket to read the data from
 * @property username name of the user for the basic authentication, ignored when [token] is set
 * @property password password of the user for the basic authentication, ignored when [token] is set
 * @property token API token to authenticate, preferred to the basic authentication when set
 * @property queryTimeout maximal duration of a single query
 *
 * @author Eric Jessé
 */
internal interface InfluxDbDataProviderConfiguration {

    val url: String

    val org: String

    val bucket: String

    val username: String?

    val password: String?

    val token: String?

    val queryTimeout: Duration
}
