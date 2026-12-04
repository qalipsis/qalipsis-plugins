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

import io.qalipsis.plugins.elasticsearch.ELASTICSEARCH_7_IMAGE
import kotlin.math.pow
import org.testcontainers.elasticsearch.ElasticsearchContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.utility.DockerImageName

internal class Elasticsearch7DataProviderIntegrationTest : AbstractElasticsearchDataProviderIntegrationTest() {

    override val container: ElasticsearchContainer = CONTAINER

    companion object {

        @Container
        @JvmStatic
        private val CONTAINER = ElasticsearchContainer(DockerImageName.parse(ELASTICSEARCH_7_IMAGE))
            .withCreateContainerCmdModifier {
                it.hostConfig!!.withMemory(1024 * 1024.0.pow(2).toLong()).withCpuCount(2)
            }
            .withEnv("ES_JAVA_OPTS", "-Xms512m -Xmx512m")
            .withEnv("action.destructive_requires_name", "false")
            .withEnv("xpack.security.enabled", "false")
    }
}
