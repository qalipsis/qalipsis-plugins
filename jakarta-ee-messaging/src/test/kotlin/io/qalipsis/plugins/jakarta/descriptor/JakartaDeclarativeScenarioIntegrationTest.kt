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

package io.qalipsis.plugins.jakarta.descriptor

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.containsOnly
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import com.fasterxml.jackson.databind.ObjectMapper
import io.qalipsis.plugins.jakarta.Constants
import io.qalipsis.runtime.test.QalipsisTestRunner
import jakarta.jms.BytesMessage
import jakarta.jms.ConnectionFactory
import jakarta.jms.Message
import jakarta.jms.TextMessage
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.testcontainers.containers.GenericContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import kotlin.math.pow
import org.apache.activemq.ActiveMQConnectionFactory as ActiveMqClassicConnectionFactory
import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory as ArtemisConnectionFactory

/**
 * Runs the declarative scenarios of the folder `scenarios`, equivalent to the Kotlin scenarios of the plugin and to
 * the integration test of the producer, and verifies the providers having a test container: ActiveMQ Artemis (Core
 * protocol and AMQP 1.0) and ActiveMQ Classic.
 */
@Testcontainers
internal class JakartaDeclarativeScenarioIntegrationTest {

    @Test
    @Timeout(50)
    fun `should run the declarative consumer scenario joining two queues`() {
        val json = ObjectMapper()
        send(artemisFactory(), "queue-1", json.writeValueAsString(mapOf("id" to "10", "name" to "alex")))
        send(artemisFactory(), "queue-1", json.writeValueAsString(mapOf("id" to "20", "name" to "bob")))
        send(artemisFactory(), "queue-2", json.writeValueAsString(mapOf("id" to "10", "name" to "charly")))
        send(artemisFactory(), "queue-2", json.writeValueAsString(mapOf("id" to "20", "name" to "david")))

        assertThat(runOnArtemis("yaml-consumer-jakarta")).isEqualTo(0)
    }

    @Test
    @Timeout(50)
    fun `should run the declarative consumer scenario with the string deserializer and the defaults`() {
        send(artemisFactory(), "queue-3", "jakarta", "jakarta2")

        assertThat(runOnArtemis("yaml-consumer-jakarta-string-deserializer")).isEqualTo(0)
    }

    @Test
    @Timeout(50)
    fun `should fail when the verification of the consumed messages fails`() {
        send(artemisFactory(), "queue-3", "jakarta", "unexpected")

        assertThat(runOnArtemis("yaml-consumer-jakarta-string-deserializer")).isNotEqualTo(0)
    }

    @Test
    @Timeout(50)
    fun `should run the declarative producer scenario with literal records`() {
        assertThat(runOnArtemis("yaml-producer-jakarta")).isEqualTo(0)

        assertThat(receive(artemisFactory(), "produced-queue", 2)).containsExactly("hello-queue", "another message")
    }

    @Test
    @Timeout(50)
    fun `should run the declarative producer scenario creating a record for each item`() {
        assertThat(runOnArtemis("yaml-producer-jakarta-for-each")).isEqualTo(0)

        assertThat(receive(artemisFactory(), "produced-each", 3)).containsOnly("text-1", "text-2", "text-3")
    }

    @Test
    @Timeout(50)
    fun `should fail when the verification of the produced records fails`() {
        assertThat(runOnArtemis("yaml-producer-jakarta-for-each", "jakarta.expected.count=4")).isNotEqualTo(0)

        receive(artemisFactory(), "produced-each", 3)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("providers")
    @Timeout(60)
    fun `should consume with the provider`(provider: String, url: String, factory: ConnectionFactory) {
        val queue = "consumed-$provider"
        send(factory, queue, "message-1", "message-2")

        assertThat(run("yaml-consumer-jakarta-provider", provider, url, queue)).isEqualTo(0)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("providers")
    @Timeout(60)
    fun `should produce with the provider`(provider: String, url: String, factory: ConnectionFactory) {
        val queue = "produced-$provider"

        assertThat(run("yaml-producer-jakarta-provider", provider, url, queue)).isEqualTo(0)

        assertThat(receive(factory, queue, 2)).containsOnly("""{"id":1}""", """{"id":2}""")
    }

    private fun runOnArtemis(scenario: String, vararg configuration: String) = QalipsisTestRunner.withScenarios(scenario)
        .withConfiguration(
            "jakarta.url=tcp://${artemis.host}:${artemis.getMappedPort(CORE_PORT)}",
            "jakarta.password=${Constants.CONTAINER_PASSWORD}",
            *configuration
        )
        .execute()

    private fun run(scenario: String, provider: String, url: String, queue: String) = QalipsisTestRunner.withScenarios(scenario)
        .withConfiguration(
            "jakarta.provider=$provider",
            "jakarta.url=$url",
            "jakarta.username=${Constants.CONTAINER_USER_NAME}",
            "jakarta.password=${Constants.CONTAINER_PASSWORD}",
            "jakarta.queue=$queue"
        )
        .execute()

    /**
     * Sends the [messages] as bytes, as the Kotlin scenario does.
     */
    private fun send(factory: ConnectionFactory, queue: String, vararg messages: String) {
        factory.createConnection(Constants.CONTAINER_USER_NAME, Constants.CONTAINER_PASSWORD).use { connection ->
            val session = connection.createSession()
            val producer = session.createProducer(session.createQueue(queue))
            messages.forEach { producer.send(session.createBytesMessage().apply { writeBytes(it.toByteArray()) }) }
        }
    }

    /**
     * Receives [count] messages of the [queue], as texts.
     */
    private fun receive(factory: ConnectionFactory, queue: String, count: Int): List<String> =
        factory.createConnection(Constants.CONTAINER_USER_NAME, Constants.CONTAINER_PASSWORD).use { connection ->
            connection.start()
            val session = connection.createSession()
            val consumer = session.createConsumer(session.createQueue(queue))
            List(count) { text(consumer.receive(RECEIVE_TIMEOUT_MS)) }
        }

    private fun text(message: Message): String = when (message) {
        is TextMessage -> message.text
        is BytesMessage -> ByteArray(message.bodyLength.toInt()).also { message.readBytes(it) }.decodeToString()
        else -> error("Unexpected message $message")
    }

    companion object {

        private const val CORE_PORT = 61616

        private const val AMQP_PORT = 5672

        private const val OPENWIRE_PORT = 61616

        private const val RECEIVE_TIMEOUT_MS = 10_000L

        private const val ACTIVEMQ_CLASSIC_IMAGE = "apache/activemq-classic:5.18.6"

        private val MEMORY = 256 * 1024.0.pow(2).toLong()

        @Container
        @JvmStatic
        private val artemis = GenericContainer<Nothing>(Constants.DOCKER_IMAGE).apply {
            withExposedPorts(CORE_PORT, AMQP_PORT)
            withCreateContainerCmdModifier { it.hostConfig!!.withMemory(MEMORY).withCpuCount(1) }
            withEnv(Constants.CONTAINER_USER_NAME_ENV_KEY, Constants.CONTAINER_USER_NAME)
            withEnv(Constants.CONTAINER_PASSWORD_ENV_KEY, Constants.CONTAINER_PASSWORD)
        }

        @Container
        @JvmStatic
        private val activeMqClassic = GenericContainer<Nothing>(ACTIVEMQ_CLASSIC_IMAGE).apply {
            withExposedPorts(OPENWIRE_PORT)
            withCreateContainerCmdModifier { it.hostConfig!!.withMemory(MEMORY).withCpuCount(1) }
            withEnv("ACTIVEMQ_CONNECTION_USER", Constants.CONTAINER_USER_NAME)
            withEnv("ACTIVEMQ_CONNECTION_PASSWORD", Constants.CONTAINER_PASSWORD)
        }

        private fun artemisFactory() = ArtemisConnectionFactory("tcp://${artemis.host}:${artemis.getMappedPort(CORE_PORT)}")

        /**
         * Providers having a test container, ActiveMQ Classic sending synchronously since its client does not support
         * the asynchronous sending.
         */
        @JvmStatic
        fun providers(): List<Arguments> {
            val classicUrl = "tcp://${activeMqClassic.host}:${activeMqClassic.getMappedPort(OPENWIRE_PORT)}"
            return listOf(
                Arguments.of(ArtemisProvider.name, "tcp://${artemis.host}:${artemis.getMappedPort(CORE_PORT)}", artemisFactory()),
                Arguments.of(AmqpProvider.name, "amqp://${artemis.host}:${artemis.getMappedPort(AMQP_PORT)}", artemisFactory()),
                Arguments.of(ActiveMqProvider.name, classicUrl, ActiveMqClassicConnectionFactory(classicUrl))
            )
        }
    }
}
