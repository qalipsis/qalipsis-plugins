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

package io.qalipsis.plugins.kafka.descriptor

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import io.qalipsis.plugins.kafka.Constants
import io.qalipsis.runtime.test.QalipsisTestRunner
import org.apache.kafka.clients.admin.AdminClient
import org.apache.kafka.clients.admin.AdminClientConfig
import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.serialization.Serdes
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.testcontainers.containers.KafkaContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import java.util.Properties
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs the declarative scenarios of the folder `scenarios`, equivalent to the Kotlin scenarios of
 * [io.qalipsis.plugins.kafka.consumer.KafkaConsumerScenario].
 */
@Testcontainers
internal class KafkaDeclarativeScenarioIntegrationTest {

    @Test
    @Timeout(30)
    fun `should consume the records of two topics and join them`() {
        val exitCode = run("yaml-consumer-kafka")

        assertThat(exitCode).isEqualTo(0)
    }

    @Test
    @Timeout(30)
    fun `should fail when the verification of the joined records fails`() {
        // The values of the left topic start with another prefix than the one verified.
        val exitCode = run("yaml-consumer-kafka", "kafka.left.prefix=Wrong #")

        assertThat(exitCode).isNotEqualTo(0)
    }

    @Test
    @Timeout(30)
    fun `should consume the records with the bootstrap of the defaults`() {
        val exitCode = run("yaml-consumer-kafka-with-defaults")

        assertThat(exitCode).isEqualTo(0)
    }

    /**
     * Executes the scenario with a new consumer group, so that it reads all the records from the earliest offset.
     */
    private fun run(scenario: String, vararg configuration: String) =
        QalipsisTestRunner.withScenarios(scenario).withEnvironments("scenario")
            .withConfiguration("kafka.bootstrap=$bootstrap", "kafka.group=group-${groups.incrementAndGet()}", *configuration)
            .execute()

    companion object {

        private const val MINIONS = 20

        @Container
        @JvmStatic
        private val container = KafkaContainer(DockerImageName.parse(Constants.DOCKER_IMAGE)).apply {
            withCreateContainerCmdModifier { cmd ->
                cmd.hostConfig!!.withMemory(Constants.DOCKER_MAX_MEMORY).withCpuCount(Constants.DOCKER_CPU_COUNT.toLong())
            }
            withEnv(Constants.KAFKA_HEAP_OPTS_ENV, Constants.KAFKA_HEAP_OPTS_ENV_VALUE)
        }

        private lateinit var bootstrap: String

        private val groups = AtomicInteger()

        /**
         * Creates the topics and their records once for all the scenarios.
         */
        @BeforeAll
        @JvmStatic
        fun setUpTopics() {
            bootstrap = container.bootstrapServers.substring("PLAINTEXT://".length)
            AdminClient.create(mapOf<String, Any>(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG to bootstrap)).use { admin ->
                admin.createTopics(listOf(LEFT, RIGHT, DEFAULTS).map { NewTopic(it, 1, 1) }).all().get()
            }
            KafkaProducer(Properties().also {
                it[ProducerConfig.BOOTSTRAP_SERVERS_CONFIG] = bootstrap
            }, Serdes.Integer().serializer(), Serdes.String().serializer()).use { producer ->
                (1..2 * MINIONS).forEach { producer.send(ProducerRecord(RIGHT, it, "Right #$it")) }
                // Only one record out of two has a match on the left side.
                (1..2 * MINIONS).filter { it % 2 == 0 }.forEach { producer.send(ProducerRecord(LEFT, it, "Left #$it")) }
                (1..MINIONS).forEach { producer.send(ProducerRecord(DEFAULTS, it, "Defaults #$it")) }
                producer.flush()
            }
        }

        private const val LEFT = "yaml-left"
        private const val RIGHT = "yaml-right"
        private const val DEFAULTS = "yaml-defaults"
    }
}
