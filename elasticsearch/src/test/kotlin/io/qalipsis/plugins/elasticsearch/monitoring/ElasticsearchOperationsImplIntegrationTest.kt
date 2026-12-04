/*
 * QALIPSIS
 * Copyright (C) 2025 AERIS IT Solutions GmbH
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

package io.qalipsis.plugins.elasticsearch.monitoring

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import io.aerisconsulting.catadioptre.getProperty
import io.qalipsis.plugins.elasticsearch.ELASTICSEARCH_8_IMAGE
import io.qalipsis.plugins.elasticsearch.monitoring.events.ElasticsearchEventsConfiguration
import kotlin.math.pow
import org.apache.http.util.EntityUtils
import org.elasticsearch.client.Request
import org.elasticsearch.client.ResponseException
import org.elasticsearch.client.RestClient
import org.junit.jupiter.api.Test
import org.testcontainers.elasticsearch.ElasticsearchContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName

/**
 * Verifies the authentication of the client built by [ElasticsearchOperationsImpl] against a secured Elasticsearch.
 */
@Testcontainers
internal class ElasticsearchOperationsImplIntegrationTest {

    @Test
    internal fun `given credentials and no proxy when building the client then the requests are authenticated`() {
        val operations = ElasticsearchOperationsImpl()

        operations.buildClient(configuration(username = USERNAME, password = PASSWORD))

        operations.initializeTemplate(configuration(username = USERNAME, password = PASSWORD), PublishingMode.EVENTS)
        assertThat(templateExists(operations)).isEqualTo(true)
    }

    @Test
    internal fun `given no credentials when building the client then the requests are refused`() {
        val operations = ElasticsearchOperationsImpl()

        operations.buildClient(configuration(username = null, password = null))

        assertFailure { operations.initializeTemplate(configuration(), PublishingMode.EVENTS) }
            .isInstanceOf(ResponseException::class)
            .prop(ResponseException::getResponse).transform { it.statusLine.statusCode }.isEqualTo(UNAUTHORIZED)
    }

    private fun configuration(username: String? = null, password: String? = null) =
        ElasticsearchEventsConfiguration().also {
            it.urls = listOf("http://${CONTAINER.httpHostAddress}")
            it.indexPrefix = INDEX_PREFIX
            it.username = username
            it.password = password
        }

    private fun templateExists(operations: ElasticsearchOperationsImpl): Boolean {
        val client = operations.getProperty<RestClient>("restClient")
        val response = client.performRequest(Request("GET", "_template/qalipsis-${PublishingMode.EVENTS.value}"))
        return EntityUtils.toString(response.entity).contains(INDEX_PREFIX)
    }

    private companion object {

        const val USERNAME = "elastic"

        const val PASSWORD = "the-secret-password"

        const val INDEX_PREFIX = "qalipsis-secured-events"

        const val UNAUTHORIZED = 401

        @Container
        @JvmStatic
        val CONTAINER: ElasticsearchContainer = ElasticsearchContainer(DockerImageName.parse(ELASTICSEARCH_8_IMAGE))
            .withCreateContainerCmdModifier {
                it.hostConfig!!.withMemory(512 * 1024.0.pow(2).toLong()).withCpuCount(2)
            }
            .withEnv("ES_JAVA_OPTS", "-Xms256m -Xmx256m")
            .withEnv("xpack.security.enabled", "true")
            .withEnv("xpack.security.http.ssl.enabled", "false")
            .withPassword(PASSWORD)
    }
}
