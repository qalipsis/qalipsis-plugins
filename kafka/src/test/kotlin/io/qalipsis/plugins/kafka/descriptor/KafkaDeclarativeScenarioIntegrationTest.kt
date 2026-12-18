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
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.clients.consumer.OffsetResetStrategy
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.serialization.Deserializer
import org.apache.kafka.common.serialization.Serdes
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.testcontainers.containers.KafkaContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import java.time.Duration
import java.util.Properties
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs the declarative scenarios of the folder `scenarios`, equivalent to the Kotlin scenarios of
 * [io.qalipsis.plugins.kafka.consumer.KafkaConsumerScenario] and [io.qalipsis.plugins.kafka.producer.KafkaProducerScenario].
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

    @Test
    @Timeout(30)
    fun `should produce a record for each consumed record`() {
        val exitCode = run("yaml-producer-kafka")

        assertThat(exitCode).isEqualTo(0)
        assertThat(consume(PRODUCED, MINIONS, Serdes.Integer().deserializer()))
            .isEqualTo((1..MINIONS).associateWith { "Produced Source #$it" })
    }

    @Test
    @Timeout(30)
    fun `should fail when the verification of the produced records fails`() {
        val exitCode = run("yaml-producer-kafka", "kafka.source.prefix=Wrong #")

        assertThat(exitCode).isNotEqualTo(0)
    }

    @Test
    @Timeout(30)
    fun `should produce several records for each consumed record`() {
        val exitCode = run("yaml-producer-kafka-for-each")

        assertThat(exitCode).isEqualTo(0)
        assertThat(consume(PRODUCED_COPIES, 2 * MINIONS, Serdes.String().deserializer())).isEqualTo(
            (1..MINIONS).flatMap { key ->
                (1..2).map { copy -> "$key-$copy" to """{"copy":$copy,"source":"Source #$key"}""" }
            }.toMap()
        )
    }

    /**
     * Reads the records of [topic] from the beginning, until [count] distinct keys are received.
     */
    private fun <K> consume(topic: String, count: Int, keyDeserializer: Deserializer<K>): Map<K, String> {
        val records = mutableMapOf<K, String>()
        KafkaConsumer(
            mapOf<String, Any>(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG to bootstrap,
                ConsumerConfig.GROUP_ID_CONFIG to "verifier-${groups.incrementAndGet()}",
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG to OffsetResetStrategy.EARLIEST.name.lowercase()
            ), keyDeserializer, Serdes.String().deserializer()
        ).use { consumer ->
            consumer.subscribe(listOf(topic))
            while (records.size < count) {
                consumer.poll(Duration.ofMillis(100)).forEach { records[it.key()] = it.value() }
            }
        }
        return records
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
                admin.createTopics(listOf(LEFT, RIGHT, DEFAULTS, SOURCE, PRODUCED, PRODUCED_COPIES).map { NewTopic(it, 1, 1) }).all().get()
            }
            KafkaProducer(Properties().also {
                it[ProducerConfig.BOOTSTRAP_SERVERS_CONFIG] = bootstrap
            }, Serdes.Integer().serializer(), Serdes.String().serializer()).use { producer ->
                (1..2 * MINIONS).forEach { producer.send(ProducerRecord(RIGHT, it, "Right #$it")) }
                // Only one record out of two has a match on the left side.
                (1..2 * MINIONS).filter { it % 2 == 0 }.forEach { producer.send(ProducerRecord(LEFT, it, "Left #$it")) }
                (1..MINIONS).forEach { producer.send(ProducerRecord(DEFAULTS, it, "Defaults #$it")) }
                (1..MINIONS).forEach { producer.send(ProducerRecord(SOURCE, it, "Source #$it")) }
                producer.flush()
            }
        }

        private const val LEFT = "yaml-left"
        private const val RIGHT = "yaml-right"
        private const val DEFAULTS = "yaml-defaults"
        private const val SOURCE = "yaml-producer-source"
        private const val PRODUCED = "yaml-produced"
        private const val PRODUCED_COPIES = "yaml-produced-copies"
    }
}
