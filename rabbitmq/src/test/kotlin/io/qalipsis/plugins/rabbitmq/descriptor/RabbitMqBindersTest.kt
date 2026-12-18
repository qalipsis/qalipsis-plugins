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
import assertk.assertions.containsOnly
import assertk.assertions.hasSize
import assertk.assertions.index
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNull
import com.fasterxml.jackson.databind.JsonNode
import io.mockk.every
import io.mockk.mockk
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.messaging.deserializer.MessageJsonDeserializer
import io.qalipsis.api.messaging.deserializer.MessageStringDeserializer
import io.qalipsis.api.scenario.descriptor.DescriptorException
import io.qalipsis.api.steps.StepMonitoringConfiguration
import io.qalipsis.core.scenario.descriptor.TestAssembler
import io.qalipsis.plugins.rabbitmq.configuration.RabbitMqConnectionConfiguration
import io.qalipsis.plugins.rabbitmq.consumer.RabbitMqConsumerStepSpecificationImpl
import io.qalipsis.plugins.rabbitmq.producer.RabbitMqProducerRecord
import io.qalipsis.plugins.rabbitmq.producer.RabbitMqProducerStepSpecificationImpl
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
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
@OptIn(ExperimentalCoroutinesApi::class)
internal class RabbitMqBindersTest {

    private val context = mockk<StepContext<*, *>>(relaxed = true) {
        every { minionId } returns "minion-1"
    }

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

    @Test
    fun `should bind a producer with a literal list of records and all its options`() = runTest {
        val step = produce(
            """
            - rabbitmq.produce:
                connection: { host: rabbitmq.local, port: 5673, username: user, password: pass, virtualHost: /tests }
                records:
                  - exchange: orders
                    routingKey: "{{ input.country }}"
                    value: "order-{{ input.id }}"
                    properties:
                      contentType: text/plain
                      contentEncoding: UTF-8
                      headers: { minion: "{{ context.minionId }}", id: "{{ input.id }}" }
                      deliveryMode: 2
                      priority: 5
                      correlationId: "{{ input.id }}"
                      replyTo: replies
                      expiration: "60000"
                      messageId: message-1
                      type: order
                      userId: user
                      appId: qalipsis
                  - { exchange: archive, value: "{{ input }}" }
                concurrency: 3
                monitoring: { events: true, meters: false }
            """
        )

        assertThat(step).all {
            transform { it.connectionConfiguration }.isEqualTo(
                RabbitMqConnectionConfiguration(
                    username = "user", password = "pass", virtualHost = "/tests", host = "rabbitmq.local", port = 5673
                )
            )
            transform { it.concurrency }.isEqualTo(3)
            transform { it.monitoring }.isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
        }
        val records = step.recordsFactory(context, mapOf("id" to 12, "country" to "fr"))
        assertThat(records).all {
            hasSize(2)
            index(0).all {
                transform { it.exchange to it.routingKey }.isEqualTo("orders" to "fr")
                transform { it.value.decodeToString() }.isEqualTo("order-12")
                transform { it.props!! }.all {
                    transform { it.contentType to it.contentEncoding }.isEqualTo("text/plain" to "UTF-8")
                    transform { it.headers }.isEqualTo(mapOf<String, Any>("minion" to "minion-1", "id" to 12L))
                    transform { it.deliveryMode to it.priority }.isEqualTo(2 to 5)
                    transform { listOf(it.correlationId, it.replyTo, it.expiration, it.messageId) }
                        .isEqualTo(listOf("12", "replies", "60000", "message-1"))
                    transform { listOf(it.type, it.userId, it.appId) }.isEqualTo(listOf("order", "user", "qalipsis"))
                }
            }
            index(1).all {
                transform { it.exchange to it.routingKey }.isEqualTo("archive" to "")
                transform { it.value.decodeToString() }.isEqualTo("""{"id":12,"country":"fr"}""")
                transform { it.props }.isNull()
            }
        }
    }

    @Test
    fun `should bind a producer creating a record for each item, with the defaults of the scenario`() = runTest {
        val step = produce(
            load = """
            - rabbitmq.produce:
                forEach: input.ids
                as: id
                record: { exchange: orders, routingKey: "key-{{ id }}", value: "text-{{ id }}" }
            """,
            scenario = "defaults: { rabbitmq: { connection: { host: rabbitmq.local }, monitoring: { meters: false } } }"
        )

        assertThat(step).all {
            transform { it.connectionConfiguration }.isEqualTo(RabbitMqConnectionConfiguration(host = "rabbitmq.local"))
            transform { it.concurrency }.isEqualTo(1)
            transform { it.monitoring }.isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
        }
        assertThat(step.recordsFactory(context, mapOf("ids" to listOf(1, 2))).map { it.routingKey to it.value.decodeToString() })
            .containsOnly("key-1" to "text-1", "key-2" to "text-2")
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

    /**
     * Binds the producer of [load], after a step returning a constant.
     */
    private fun produce(load: String, scenario: String = ""): RabbitMqProducerStepSpecificationImpl<*> =
        assembler.assemble(scenario = scenario, load = "$RETURNS\n${load.trimIndent()}").rootSteps.single().nextSteps.single()
            as RabbitMqProducerStepSpecificationImpl<*>

    companion object {

        private lateinit var assembler: TestAssembler

        private const val RETURNS = "- returns: { value: 1 }"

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
            ),
            Arguments.of(
                "$RETURNS\n- rabbitmq.produce:\n    record: { exchange: orders, value: text }",
                "7:5: One of the properties records, forEach is expected"
            ),
            Arguments.of(
                "$RETURNS\n- rabbitmq.produce:\n    records: [ { exchange: orders } ]",
                "7:16: The property 'value' is missing"
            ),
            Arguments.of(
                "$RETURNS\n- rabbitmq.produce:\n    records: [ { exchange: orders, value: text } ]\n    concurrency: 0",
                "8:18: The value of 'concurrency' should be at least 1"
            )
        )
    }
}
