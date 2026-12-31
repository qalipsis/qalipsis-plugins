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

package io.qalipsis.plugins.image

import assertk.all
import assertk.assertThat
import assertk.assertions.contains
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.Network
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.utility.MountableFile
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Runs QALIPSIS from the image built by the task buildImage, whose name is given by the system property qalipsis.image.
 */
@Timeout(value = 5, unit = TimeUnit.MINUTES)
internal class QalipsisImageIntegrationTest {

    private val testNetwork = Network.newNetwork()

    private val containers = mutableListOf<GenericContainer<*>>()

    @AfterEach
    fun tearDown() {
        containers.forEach(GenericContainer<*>::stop)
        testNetwork.close()
    }

    @Test
    fun `given the image when listing the step types then the steps of all the plugins are listed`() {
        val logs = runQalipsis("--step-types")

        assertThat(logs).all {
            PLUGIN_STEP_TYPES.forEach { contains("\"$it\"") }
        }
    }

    @Test
    fun `given an HTTP server when running a declarative scenario with the Netty plugin then the campaign succeeds`() {
        dependency(GenericContainer<Nothing>(NGINX_IMAGE).apply { waitingFor(Wait.forHttp("/")) }, alias = "sut")

        runQalipsis(
            "--autostart", "--scenario-file-only", "--scenario-file", scenario("image-netty-http.yaml"),
            "-c", "sut.url=http://sut:80/"
        )
    }

    @Test
    fun `given an Artemis broker when running a declarative scenario with the Jakarta messaging plugin then the bundled client connects`() {
        dependency(GenericContainer<Nothing>(ARTEMIS_IMAGE).apply {
            withEnv("AMQ_USER", BROKER_USER)
            withEnv("AMQ_PASSWORD", BROKER_PASSWORD)
            waitingFor(Wait.forListeningPort())
            withExposedPorts(ARTEMIS_PORT)
        }, alias = "broker")

        runQalipsis(
            "--autostart", "--scenario-file-only", "--scenario-file", scenario("image-jakarta-produce.yaml"),
            "-c", "jakarta.url=tcp://broker:$ARTEMIS_PORT",
            "-c", "jakarta.username=$BROKER_USER",
            "-c", "jakarta.password=$BROKER_PASSWORD"
        )
    }

    @Test
    fun `given an Artemis broker when running a declarative scenario with the JMS plugin then the relocated javax client connects`() {
        dependency(GenericContainer<Nothing>(ARTEMIS_IMAGE).apply {
            withEnv("AMQ_USER", BROKER_USER)
            withEnv("AMQ_PASSWORD", BROKER_PASSWORD)
            waitingFor(Wait.forListeningPort())
            withExposedPorts(ARTEMIS_PORT)
        }, alias = "broker")

        runQalipsis(
            "--autostart", "--scenario-file-only", "--scenario-file", scenario("image-jms-produce.yaml"),
            "-c", "jms.url=tcp://broker:$ARTEMIS_PORT",
            "-c", "jms.username=$BROKER_USER",
            "-c", "jms.password=$BROKER_PASSWORD"
        )
    }

    private fun dependency(container: GenericContainer<*>, alias: String) {
        container.withNetwork(testNetwork).withNetworkAliases(alias).start()
        containers += container
    }

    private fun scenario(file: String) = "$SCENARIOS_DIR/$file"

    /**
     * Starts QALIPSIS from the image with the given arguments, waits for its end and returns its logs.
     * The start fails when the process exits with a status other than 0.
     */
    private fun runQalipsis(vararg arguments: String): String {
        val qalipsis = GenericContainer<Nothing>(System.getProperty("qalipsis.image")).apply {
            withNetwork(testNetwork)
            arguments.filter { it.startsWith(SCENARIOS_DIR) }.forEach {
                withCopyFileToContainer(MountableFile.forClasspathResource(it.removePrefix("/app/")), it)
            }
            withCommand(*arguments)
            // The logs of QALIPSIS are kept in the report of the test, to analyze the failures.
            withLogConsumer { print(it.utf8String) }
            withStartupCheckStrategy(OneShotStartupCheckStrategy().withTimeout(Duration.ofMinutes(3)))
        }
        containers += qalipsis
        qalipsis.start()
        return qalipsis.logs
    }

    private companion object {

        const val SCENARIOS_DIR = "/app/scenarios"

        const val NGINX_IMAGE = "nginx:1.27-alpine"

        const val ARTEMIS_IMAGE = "quay.io/artemiscloud/activemq-artemis-broker-init:artemis.2.38.0"

        const val ARTEMIS_PORT = 61616

        const val BROKER_USER = "qalipsis_user"

        const val BROKER_PASSWORD = "qalipsis_password"

        /**
         * One step type of each plugin providing steps; the plugins graphite, mail, slack and timescaledb also provide
         * publishers of events and meters.
         */
        val PLUGIN_STEP_TYPES = listOf(
            "cassandra.poll", "elasticsearch.search", "graphite.save", "influxdb.save", "jackson.jsonToMap",
            "jakarta.produce", "jms.produce", "kafka.consume", "mongodb.save", "netty.http", "rabbitmq.produce",
            "redisLettuce.save", "sql.search"
        )
    }
}
