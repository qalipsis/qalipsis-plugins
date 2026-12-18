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


package io.qalipsis.plugins.rabbitmq.descriptor

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import com.fasterxml.jackson.databind.ObjectMapper
import com.rabbitmq.client.Channel
import com.rabbitmq.client.Connection
import com.rabbitmq.client.ConnectionFactory
import com.rabbitmq.client.MessageProperties
import io.qalipsis.plugins.rabbitmq.Constants.DOCKER_IMAGE
import io.qalipsis.runtime.test.QalipsisTestRunner
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.testcontainers.containers.RabbitMQContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import kotlin.math.pow

/**
 * Runs the declarative scenarios of the folder `scenarios`, equivalent to the Kotlin scenarios of the plugin.
 */
@Testcontainers
internal class RabbitMqDeclarativeScenarioIntegrationTest {

    private lateinit var connection: Connection

    private lateinit var channel: Channel

    @BeforeEach
    fun setUp() {
        connection = ConnectionFactory().apply {
            host = container.host
            port = container.amqpPort
            username = USER
            password = PASSWORD
        }.newConnection()
        channel = connection.createChannel()
    }

    @AfterEach
    fun tearDown() {
        channel.close()
        connection.close()
    }

    @Test
    @Timeout(30)
    fun `should run the declarative consumer scenario joining two queues`() {
        channel.exchangeDeclare("user", "fanout", true)
        listOf("user", "user-deserializer").forEach { queue ->
            channel.queueDeclare(queue, true, false, true, emptyMap())
            channel.queueBind(queue, "user", "")
        }
        listOf("10", "20").forEach { id ->
            channel.basicPublish("user", "", MessageProperties.PERSISTENT_TEXT_PLAIN, ObjectMapper().writeValueAsBytes(mapOf("id" to id)))
        }

        assertThat(run("yaml-consumer-rabbitmq")).isEqualTo(0)
    }

    @Test
    @Timeout(30)
    fun `should run the declarative consumer scenario with the string deserializer`() {
        publish("string-deserializer", "rabbitmq", "rabbitmq2")

        assertThat(run("yaml-consumer-rabbitmq-string-deserializer")).isEqualTo(0)
    }

    @Test
    @Timeout(30)
    fun `should fail when the verification of the consumed messages fails`() {
        publish("string-deserializer", "rabbitmq", "unexpected")

        assertThat(run("yaml-consumer-rabbitmq-string-deserializer")).isNotEqualTo(0)
    }

    @Test
    @Timeout(30)
    fun `should run the declarative consumer scenario with the defaults of the scenario`() {
        publish("string-deserializer-defaults", "rabbitmq-d1", "rabbitmq-d2")

        assertThat(run("yaml-consumer-rabbitmq-with-defaults")).isEqualTo(0)
    }

    /**
     * Publishes the [messages] to a direct exchange routing them to the queue having its name.
     */
    private fun publish(queue: String, vararg messages: String) {
        channel.exchangeDeclare(queue, "direct", true)
        channel.queueDeclare(queue, true, false, true, emptyMap())
        channel.queueBind(queue, queue, queue)
        messages.forEach { channel.basicPublish(queue, queue, MessageProperties.PERSISTENT_TEXT_PLAIN, it.toByteArray()) }
    }

    private fun run(scenario: String) = QalipsisTestRunner.withScenarios(scenario)
        .withConfiguration("rabbitmq.host=${container.host}", "rabbitmq.port=${container.amqpPort}")
        .execute()

    companion object {

        private const val USER = "the-user"

        private const val PASSWORD = "the-password"

        @Container
        @JvmStatic
        private val container = RabbitMQContainer(DockerImageName.parse(DOCKER_IMAGE))
            .withCreateContainerCmdModifier { it.hostConfig!!.withMemory(256 * 1024.0.pow(2).toLong()).withCpuCount(2) }
            .withAdminUser(USER)
            .withAdminPassword(PASSWORD)
    }
}
