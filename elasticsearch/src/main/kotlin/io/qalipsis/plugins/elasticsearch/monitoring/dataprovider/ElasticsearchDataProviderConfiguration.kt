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

import java.time.Duration

/**
 * Configuration of the connection of a data provider to Elasticsearch.
 *
 * @property urls URLs of the Elasticsearch nodes
 * @property pathPrefix prefix of the path to add to all the requests to Elasticsearch
 * @property indexPrefix prefix of the indices to read, the same as the one configured for the publication
 * @property username name of the user for the basic authentication, if any
 * @property password password of the user for the basic authentication, if any
 * @property proxy URL of the HTTP proxy to access Elasticsearch, if any
 * @property queryTimeout maximal duration of the execution of a single query of data series
 * @property maxRecords maximal count of records retrieved by a single request, should not exceed
 * the `max_result_window` of the indices
 *
 * @author Eric Jessé
 */
internal interface ElasticsearchDataProviderConfiguration {

    val urls: List<String>

    val pathPrefix: String

    val indexPrefix: String

    val username: String?

    val password: String?

    val proxy: String?

    val queryTimeout: Duration

    val maxRecords: Int
}
