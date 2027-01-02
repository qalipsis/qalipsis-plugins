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

package io.qalipsis.plugins.graphite.descriptor

import assertk.assertThat
import assertk.assertions.isEqualTo
import tools.jackson.module.kotlin.jacksonObjectMapper
import assertk.assertions.isNotEqualTo
import io.qalipsis.plugins.graphite.Constants
import io.qalipsis.plugins.graphite.client.GraphiteRecord
import io.qalipsis.plugins.graphite.client.GraphiteTcpClient
import io.qalipsis.plugins.graphite.client.codecs.PlaintextEncoder
import io.qalipsis.runtime.test.QalipsisTestRunner
import kotlinx.coroutines.runBlocking
import org.awaitility.kotlin.await
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import org.testcontainers.containers.BindMode
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.HttpWaitStrategy
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Clock
import java.time.Duration
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlin.math.pow

/**
 * Runs the declarative scenarios of the folder `scenarios` against a Graphite server.
 */
@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class GraphiteDeclarativeScenarioIntegrationTest {

    private val renderUrl by lazy { "http://localhost:${CONTAINER.getMappedPort(Constants.HTTP_PORT)}/render" }

    @BeforeAll
    fun saveSeries() = runBlocking {
        val client = GraphiteTcpClient<GraphiteRecord>(
            host = "localhost",
            port = CONTAINER.getMappedPort(Constants.GRAPHITE_PLAINTEXT_PORT),
            encoders = listOf(PlaintextEncoder())
        )
        client.open()
        val start = Clock.tickSeconds(ZoneId.systemDefault()).instant().minusSeconds(SECONDS_IN_THE_PAST)
        // Each series receives POINTS_PER_SERIES consecutive values, one per second.
        client.send((0L until SERIES * POINTS_PER_SERIES).map { index ->
            GraphiteRecord("$PREFIX${index / POINTS_PER_SERIES}", start.plusSeconds(index), index)
        })
        client.close()
        await.atMost(10, TimeUnit.SECONDS).until { indexedSeries().contains("$PREFIX${SERIES - 1}") }
    }

    @Test
    @Timeout(30)
    fun `should run the declarative poll scenario`() {
        val exitCode = run("graphite.url=$renderUrl")

        assertThat(exitCode).isEqualTo(0)
    }

    @Test
    @Timeout(30)
    fun `should fail when the verification of the polled series fails`() {
        val exitCode = run("graphite.url=$renderUrl", "graphite.pointsPerSeries=${POINTS_PER_SERIES + 1}")

        assertThat(exitCode).isNotEqualTo(0)
    }

    @Test
    @Timeout(40)
    fun `should run the declarative save scenario and find the saved series`() {
        val exitCode = run(*saveConfiguration(), scenario = SAVE_SCENARIO)

        assertThat(exitCode).isEqualTo(0)
        // Each minion saved its values 1, 2 and 3 in its own series.
        await.atMost(20, TimeUnit.SECONDS).until {
            savedValues("$SAVE_PREFIX*") == List(SERIES.toInt()) { listOf(3.0, 2.0, 1.0) }
        }
        // The summaries are tagged series, which are selected by their tags.
        await.atMost(20, TimeUnit.SECONDS).until {
            savedValues("seriesByTag('name=~$SUMMARY_PREFIX*','kind=summary')") == List(SERIES.toInt()) { listOf(3.0) }
        }
    }

    @Test
    @Timeout(30)
    fun `should fail when the verification of the saved records fails`() {
        val exitCode = run(*saveConfiguration(), "graphite.expectedValues=4", scenario = SAVE_SCENARIO)

        assertThat(exitCode).isNotEqualTo(0)
    }

    private fun run(vararg configuration: String, scenario: String = POLL_SCENARIO) =
        QalipsisTestRunner.withScenarios(scenario).withConfiguration(*configuration).execute()

    private fun saveConfiguration() =
        arrayOf("graphite.host=localhost", "graphite.port=${CONTAINER.getMappedPort(Constants.GRAPHITE_PLAINTEXT_PORT)}")

    /**
     * Returns the values of the series matching [target], ordered by time, without the empty points.
     */
    private fun savedValues(target: String): List<List<Double>> = jacksonObjectMapper().readTree(
        HttpClient.newHttpClient().send(
            HttpRequest.newBuilder().GET().uri(
                URI.create("$renderUrl?target=${URLEncoder.encode(target, Charsets.UTF_8)}&from=-10min&format=json&noNullPoints=True")
            ).build(),
            HttpResponse.BodyHandlers.ofString()
        ).body()
    ).values().map { series -> series["datapoints"].values().map { it[0].asDouble() } }

    private fun indexedSeries(): String = HttpClient.newHttpClient().send(
        HttpRequest.newBuilder().GET()
            .uri(URI.create("http://localhost:${CONTAINER.getMappedPort(Constants.HTTP_PORT)}/metrics/index.json"))
            .build(),
        HttpResponse.BodyHandlers.ofString()
    ).body()

    private companion object {

        const val PREFIX = "qalipsis.declarative.key."

        const val POLL_SCENARIO = "yaml-graphite-poll"

        const val SAVE_SCENARIO = "yaml-graphite-save"

        const val SAVE_PREFIX = "qalipsis.declarative.save."

        const val SUMMARY_PREFIX = "qalipsis.declarative.summary."

        /**
         * Number of series, equal to the number of minions of the scenario, each receiving one series.
         */
        const val SERIES = 5L

        const val POINTS_PER_SERIES = 3L

        const val SECONDS_IN_THE_PAST = 300L

        @Container
        @JvmStatic
        val CONTAINER = GenericContainer<Nothing>(DockerImageName.parse(Constants.GRAPHITE_IMAGE_NAME)).apply {
            withExposedPorts(Constants.HTTP_PORT, Constants.GRAPHITE_PLAINTEXT_PORT)
            setWaitStrategy(HttpWaitStrategy().forPort(Constants.HTTP_PORT).forPath("/render").forStatusCode(200))
            withStartupTimeout(Duration.ofSeconds(60))
            withCreateContainerCmdModifier { it.hostConfig!!.withMemory(512 * 1024.0.pow(2).toLong()).withCpuCount(2) }
            withClasspathResourceMapping("carbon.conf", Constants.CARBON_CONFIG_PATH, BindMode.READ_ONLY)
            withClasspathResourceMapping("storage-schemas.conf", Constants.STORAGE_SCHEMA_CONFIG_PATH, BindMode.READ_ONLY)
        }
    }
}
