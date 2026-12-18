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

package io.qalipsis.plugins.elasticsearch.descriptor

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import io.qalipsis.plugins.elasticsearch.AbstractElasticsearchIntegrationTest
import io.qalipsis.plugins.elasticsearch.ELASTICSEARCH_7_IMAGE
import io.qalipsis.runtime.test.QalipsisTestRunner
import io.qalipsis.test.io.readResource
import io.qalipsis.test.io.readResourceLines
import org.apache.http.HttpHost
import org.elasticsearch.client.RestClient
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import org.testcontainers.elasticsearch.ElasticsearchContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import java.time.Instant
import java.util.UUID
import kotlin.math.pow

/**
 * Runs the declarative scenarios of the folder `scenarios`, equivalent to the Kotlin scenario
 * [io.qalipsis.plugins.elasticsearch.poll.PollScenario] and to the integration tests of the save, multi-get and search.
 */
@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class ElasticsearchDeclarativeScenarioIntegrationTest : AbstractElasticsearchIntegrationTest() {

    private lateinit var client: RestClient

    @BeforeAll
    fun setUpAll() {
        client = RestClient.builder(HttpHost("localhost", es7.getMappedPort(HTTP_PORT), "http")).build()
        createIndex(client, MOVES_INDEX, readResource("building-moves-mapping-7.json"))
        val moves = readResourceLines("building-moves.csv").map { it.split(",") }.map { (timestamp, action, username) ->
            DocumentWithId(
                "${UUID.randomUUID()}",
                """{"timestamp":"${Instant.parse(timestamp)}","action":"$action","username":"$username"}"""
            )
        }
        bulk(client, MOVES_INDEX, moves, false)
    }

    @AfterAll
    fun tearDownAll() {
        client.close()
    }

    @Test
    @Timeout(40)
    fun `should run the declarative poll scenario`() {
        val exitCode = run("yaml-elasticsearch-poll")

        assertThat(exitCode).isEqualTo(0)
    }

    @Test
    @Timeout(40)
    fun `should fail when the verification of the joined documents fails`() {
        // The entries are joined with themselves, so that the durations of the stays are zero.
        val exitCode = run("yaml-elasticsearch-poll", "elasticsearch.exit.action=IN")

        assertThat(exitCode).isNotEqualTo(0)
    }

    @Test
    @Timeout(40)
    fun `should save the documents, fetch them and search them`() {
        val exitCode = run("yaml-elasticsearch-save-search")

        assertThat(exitCode).isEqualTo(0)
    }

    @Test
    @Timeout(40)
    fun `should fail when the verification of the searched documents fails`() {
        // Only 2 entries are saved.
        val exitCode = run("yaml-elasticsearch-save-search", "elasticsearch.search.count=3")

        assertThat(exitCode).isNotEqualTo(0)
    }

    private fun run(scenario: String, vararg configuration: String) = QalipsisTestRunner.withScenarios(scenario)
        .withConfiguration("elasticsearch.port=${es7.getMappedPort(HTTP_PORT)}", *configuration)
        .execute()

    companion object {

        private const val HTTP_PORT = 9200

        private const val MOVES_INDEX = "building-moves"

        @Container
        @JvmStatic
        private val es7 = ElasticsearchContainer(DockerImageName.parse(ELASTICSEARCH_7_IMAGE)).apply {
            withCreateContainerCmdModifier { cmd ->
                cmd.hostConfig!!.withMemory(512 * 1024.0.pow(2).toLong()).withCpuCount(2)
            }
            withEnv("ES_JAVA_OPTS", "-Xms256m -Xmx256m")
        }
    }
}
