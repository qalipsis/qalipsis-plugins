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

import assertk.all
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import com.fasterxml.jackson.databind.JsonNode
import io.qalipsis.api.messaging.deserializer.MessageJsonDeserializer
import io.qalipsis.api.messaging.deserializer.MessageStringDeserializer
import io.qalipsis.api.scenario.descriptor.DescriptorException
import io.qalipsis.api.steps.StepMonitoringConfiguration
import io.qalipsis.core.scenario.descriptor.TestAssembler
import io.qalipsis.plugins.rabbitmq.configuration.RabbitMqConnectionConfiguration
import io.qalipsis.plugins.rabbitmq.consumer.RabbitMqConsumerStepSpecificationImpl
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/**
 * Verifies the binding of the RabbitMQ steps written in declarative scenarios.
 */
internal class RabbitMqBindersTest {

    @Test
    fun `should bind a consumer with all its options`() {
        val step = bind(
            """
            - rabbitmq.consume:
                connection:
                  host: rabbitmq.local
                  port: 5673
                  username: user
                  password: pass
                  virtualHost: /tests
                  clientProperties: { connection_name: qalipsis }
                queue: orders
                prefetchCount: 20
                concurrency: 3
                deserialize: jsonNode
                monitoring: { events: true, meters: false }
            """
        )

        assertThat(step).all {
            transform { it.connectionConfiguration }.isEqualTo(
                RabbitMqConnectionConfiguration(
                    username = "user", password = "pass", virtualHost = "/tests", host = "rabbitmq.local", port = 5673,
                    clientProperties = mapOf("connection_name" to "qalipsis")
                )
            )
            transform { it.queueName }.isEqualTo("orders")
            transform { it.prefetchCount to it.concurrency }.isEqualTo(20 to 3)
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
        }
        assertThat(step.valueDeserializer.deserialize("""{"id":1}""".toByteArray())).isInstanceOf<JsonNode>()
            .transform { it["id"].asInt() }.isEqualTo(1)
    }

    @Test
    fun `should bind a consumer with the defaults of the DSL and the scenario`() {
        val step = bind(
            load = """
            - rabbitmq.consume:
                connection: { port: 5673 }
                queue: orders
                deserialize: json
            """,
            scenario = "defaults: { rabbitmq: { connection: { host: rabbitmq.local, username: user }, monitoring: { meters: false } } }"
        )

        assertThat(step).all {
            transform { it.connectionConfiguration }.isEqualTo(
                RabbitMqConnectionConfiguration(host = "rabbitmq.local", port = 5673, username = "user")
            )
            transform { it.prefetchCount to it.concurrency }.isEqualTo(10 to 1)
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
            transform { it.valueDeserializer }.isInstanceOf<MessageJsonDeserializer<*>>()
        }
        assertThat(step.valueDeserializer.deserialize("""{"id":1}""".toByteArray())).isEqualTo(mapOf("id" to 1))
    }

    @Test
    fun `should consume texts when no deserializer is set`() {
        val step = bind("- rabbitmq.consume: { queue: orders }")

        assertThat(step.valueDeserializer).isInstanceOf<MessageStringDeserializer>()
        assertThat(step.connectionConfiguration).isEqualTo(RabbitMqConnectionConfiguration())
    }

    @ParameterizedTest
    @MethodSource("errors")
    fun `should refuse a wrong usage with its location`(load: String, message: String) {
        val exception = assertThrows<DescriptorException> { assembler.assemble(load = load.trimIndent()) }

        assertThat(exception.message).isEqualTo("test.yaml:$message")
    }

    private fun bind(load: String, scenario: String = ""): RabbitMqConsumerStepSpecificationImpl<*> =
        assembler.assemble(scenario = scenario, load = load.trimIndent()).rootSteps.single()
            as RabbitMqConsumerStepSpecificationImpl<*>

    companion object {

        private lateinit var assembler: TestAssembler

        @BeforeAll
        @JvmStatic
        fun start() {
            assembler = TestAssembler()
        }

        @AfterAll
        @JvmStatic
        fun close() {
            assembler.close()
        }

        @JvmStatic
        fun errors() = listOf(
            Arguments.of(
                "- rabbitmq.consume:\n    queue: orders\n    deserialize: xml",
                "7:18: The RabbitMQ deserializer 'xml' is unknown, expected: string, bytes, json, jsonNode"
            ),
            Arguments.of(
                "- rabbitmq.consume:\n    queue: orders\n    concurrency: 0",
                "7:18: The value of 'concurrency' should be at least 1"
            ),
            Arguments.of(
                "- rabbitmq.consume:\n    queue: orders\n    connection: { port: 0 }",
                "7:25: The value of 'port' should be at least 1"
            )
        )
    }
}
