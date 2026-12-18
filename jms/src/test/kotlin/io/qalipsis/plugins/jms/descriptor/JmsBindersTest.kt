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

package io.qalipsis.plugins.jms.descriptor

import assertk.all
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isSameAs
import assertk.assertions.prop
import assertk.assertions.startsWith
import com.amazon.sqs.javamessaging.SQSConnectionFactory
import com.fasterxml.jackson.databind.JsonNode
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.scenario.descriptor.DescriptorException
import io.qalipsis.api.steps.StepMonitoringConfiguration
import io.qalipsis.core.scenario.descriptor.TestAssembler
import io.qalipsis.plugins.jms.consumer.JmsConsumerStepSpecification
import io.qalipsis.plugins.jms.deserializer.JmsStringDeserializer
import io.qalipsis.plugins.jms.producer.JmsMessageType
import io.qalipsis.plugins.jms.producer.JmsProducerRecord
import io.qalipsis.plugins.jms.producer.JmsProducerStepSpecificationImpl
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.apache.activemq.command.ActiveMQQueue
import org.apache.activemq.command.ActiveMQTopic
import org.apache.qpid.jms.JmsConnectionFactory
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import javax.jms.TextMessage
import kotlin.jvm.internal.CallableReference
import org.apache.activemq.ActiveMQConnectionFactory as ActiveMqClassicConnectionFactory
import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory as ArtemisConnectionFactory

/**
 * Verifies the binding of the JMS steps written in declarative scenarios.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class JmsBindersTest {

    private val context = mockk<StepContext<*, *>>(relaxed = true) {
        every { minionId } returns "minion-1"
    }

    @BeforeEach
    fun mockDestinations() {
        // The destinations are created by the broker, they are replaced by the ones of ActiveMQ without connection.
        mockkConstructor(JmsDestinations::class)
        coEvery { anyConstructed<JmsDestinations>().get(any(), any()) } answers {
            if (firstArg<JmsDestinationType>() == JmsDestinationType.QUEUE) ActiveMQQueue(secondArg()) else ActiveMQTopic(secondArg())
        }
    }

    @AfterEach
    fun unmockDestinations() {
        unmockkConstructor(JmsDestinations::class)
    }

    @Test
    fun `should bind a consumer of queues with all its options`() {
        val step = consume(
            """
            - jms.consume:
                connection:
                  provider: ActiveMQ
                  url: tcp://broker:61617
                  username: user
                  password: "{{ secret('jms.password') }}"
                  clientId: client-1
                  options: { jms.prefetchPolicy.all: "10" }
                queues: [ orders, invoices ]
                deserialize: jsonNode
                monitoring: { events: true, meters: false }
            """
        )

        assertThat(step).all {
            transform { it.configuration.queues }.containsExactly("orders", "invoices")
            transform { it.configuration.topics }.isEmpty()
            transform { it.configuration.topicConnectionFactory }.isNull()
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
        }
        val connector = connectorOf(step.configuration.queueConnectionFactory)
        assertThat(connector).all {
            prop(JmsConnector::provider).isSameAs(JmsProvider.ACTIVEMQ)
            prop(JmsConnector::clientId).isEqualTo("client-1")
            prop(JmsConnector::factory).isInstanceOf<ActiveMqClassicConnectionFactory>().all {
                transform { it.brokerURL }.isEqualTo("tcp://broker:61617")
                transform { it.userName to it.password }.isEqualTo("user" to SECRET)
                transform { it.prefetchPolicy.queuePrefetch }.isEqualTo(10)
            }
        }
        val message = mockk<TextMessage> { every { text } returns """{"id":1}""" }
        assertThat(step.valueDeserializer.deserialize(message)).isInstanceOf<JsonNode>()
            .transform { it["id"].asInt() }.isEqualTo(1)
    }

    @Test
    fun `should bind a consumer of topics with the defaults of the scenario`() {
        val step = consume(
            load = "- jms.consume: { topics: [ prices ] }",
            scenario = "defaults: { jms: { connection: { provider: artemis, url: 'tcp://artemis:61618' }, monitoring: { meters: false } } }"
        )

        assertThat(step).all {
            transform { it.configuration.topics }.containsExactly("prices")
            transform { it.configuration.queues }.isEmpty()
            transform { it.configuration.queueConnectionFactory }.isNull()
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
            transform { it.valueDeserializer }.isInstanceOf<JmsStringDeserializer>()
        }
        assertThat(connectorOf(step.configuration.topicConnectionFactory)).all {
            prop(JmsConnector::provider).isSameAs(JmsProvider.ARTEMIS)
            prop(JmsConnector::clientId).isNull()
            prop(JmsConnector::factory).isInstanceOf<ArtemisConnectionFactory>()
                .transform { it.toURI().toString() }.startsWith("tcp://artemis:61618?")
        }
    }

    @Test
    fun `should bind a producer with a literal list of records and all its options`() = runTest {
        val step = produce(
            """
            - jms.produce:
                connection:
                  provider: amqp
                  url: amqp://broker:5673
                  username: user
                  password: "{{ config('jms.password') }}"
                  options: { amqp.idleTimeout: "120000" }
                records:
                  - { queue: "orders-{{ input.country }}", value: "{{ input }}" }
                  - { topic: prices, type: BYTES, value: "price-{{ input.id }}" }
                  - { queue: archive, type: text, value: "{{ context.minionId }}" }
                  - { queue: objects, type: OBJECT, value: "{{ input.id }}" }
                monitoring: { events: true, meters: false }
            """
        )

        assertThat(step.monitoringConfig).isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
        assertThat(connectorOf(step.connectionFactory).factory).isInstanceOf<JmsConnectionFactory>().all {
            transform { it.remoteURI }.isEqualTo("amqp://broker:5673?amqp.idleTimeout=120000")
            transform { it.username to it.password }.isEqualTo("user" to CONFIGURED_PASSWORD)
        }
        val records = step.recordsFactory(context, mapOf("id" to 12, "country" to "fr"))
        assertThat(records.map { it.copy(value = if (it.value is ByteArray) (it.value as ByteArray).decodeToString() else it.value) })
            .containsExactly(
                JmsProducerRecord(ActiveMQQueue("orders-fr"), JmsMessageType.TEXT, """{"id":12,"country":"fr"}"""),
                JmsProducerRecord(ActiveMQTopic("prices"), JmsMessageType.BYTES, "price-12"),
                JmsProducerRecord(ActiveMQQueue("archive"), JmsMessageType.TEXT, "minion-1"),
                JmsProducerRecord(ActiveMQQueue("objects"), JmsMessageType.OBJECT, 12L)
            )
        assertThat(records[1].value).isInstanceOf<ByteArray>()
    }

    @Test
    fun `should bind a producer creating a record for each item, with the defaults of the scenario`() = runTest {
        val step = produce(
            load = """
            - jms.produce:
                forEach: input.ids
                as: id
                record: { queue: "queue-{{ id }}", value: "text-{{ id }}" }
            """,
            scenario = """defaults: { jms: { connection: { provider: sqs, region: eu-west-1, endpoint: 'http://sqs:4566',
                |username: key, password: "{{ secret('jms.password') }}", options: { numberOfMessagesToPrefetch: "5" } } } }"""
                .trimMargin().replace("\n", "")
        )

        assertThat(connectorOf(step.connectionFactory)).all {
            prop(JmsConnector::provider).isSameAs(JmsProvider.SQS)
            prop(JmsConnector::factory).isInstanceOf<SQSConnectionFactory>()
        }
        assertThat(step.recordsFactory(context, mapOf("ids" to listOf(1, 2)))).containsExactly(
            JmsProducerRecord(ActiveMQQueue("queue-1"), JmsMessageType.TEXT, "text-1"),
            JmsProducerRecord(ActiveMQQueue("queue-2"), JmsMessageType.TEXT, "text-2")
        )
    }

    @Test
    fun `should fail at runtime when a message type evaluated from the input is unknown`() = runTest {
        val step = produce("- jms.produce:\n    connection: { provider: activemq }\n    records: [ { queue: q, type: \"{{ input }}\", value: v } ]")

        val exception = assertThrows<IllegalArgumentException> { step.recordsFactory(context, "MAP") }

        assertThat(exception.message).isEqualTo("The message type 'MAP' is unknown, expected: TEXT, BYTES, OBJECT")
    }

    @ParameterizedTest
    @MethodSource("errors")
    fun `should refuse a wrong usage with its location`(load: String, message: String) {
        val exception = assertThrows<DescriptorException> { assembler.assemble(load = load.trimIndent()) }

        assertThat(exception.message).isEqualTo("test.yaml:$message")
    }

    private fun consume(load: String, scenario: String = ""): JmsConsumerStepSpecification<*> =
        assembler.assemble(scenario = scenario, load = load.trimIndent()).rootSteps.single() as JmsConsumerStepSpecification<*>

    /**
     * Binds the producer of [load], after a step returning a constant.
     */
    @Suppress("UNCHECKED_CAST")
    private fun produce(load: String, scenario: String = ""): JmsProducerStepSpecificationImpl<Any?> =
        assembler.assemble(scenario = scenario, load = "$RETURNS\n${load.trimIndent()}").rootSteps.single().nextSteps.single()
            as JmsProducerStepSpecificationImpl<Any?>

    companion object {

        private const val SECRET = "the-secret"

        private const val CONFIGURED_PASSWORD = "the-configured-password"

        private const val RETURNS = "- returns: { value: 1 }"

        private lateinit var assembler: TestAssembler

        /**
         * Returns the [JmsConnector] of the function reference set as connection factory of a step.
         */
        fun connectorOf(factory: Any?) = (factory as CallableReference).boundReceiver as JmsConnector

        @BeforeAll
        @JvmStatic
        fun start() {
            assembler = TestAssembler("qalipsis.secrets.jms.password" to SECRET, "jms.password" to CONFIGURED_PASSWORD)
        }

        @AfterAll
        @JvmStatic
        fun close() {
            assembler.close()
        }

        private const val ACTIVEMQ = "connection: { provider: activemq }"

        @JvmStatic
        fun errors() = listOf(
            // Connection.
            Arguments.of(
                "- jms.consume:\n    queues: [ q ]\n    connection: { provider: hornetq }",
                "7:29: The JMS provider 'hornetq' is unknown, expected: activemq, artemis, ibmmq, amqp, sqs"
            ),
            Arguments.of(
                "- jms.consume:\n    queues: [ q ]\n    connection: { provider: ibmmq, url: tcp://mq:1414 }",
                "7:36: The property 'url' is not supported by the provider 'ibmmq', expected: provider, username, " +
                        "password, clientId, options, host, port, queueManager, channel, transportType, sslCipherSuite"
            ),
            Arguments.of(
                "- jms.consume:\n    queues: [ q ]\n    connection: { provider: artemis, password: secret }",
                "7:48: The value of 'password' is a secret, it is only accepted as {{ secret('…') }} or {{ config('…') }}"
            ),
            Arguments.of(
                "- jms.consume:\n    queues: [ q ]\n    connection: { provider: amqp, options: { sslKeyStorePassword: pass } }",
                "7:67: The value of 'sslKeyStorePassword' is a secret, it is only accepted as {{ secret('…') }} or {{ config('…') }}"
            ),
            Arguments.of(
                "- jms.consume:\n    queues: [ q ]\n    connection: { provider: ibmmq, port: 0 }",
                "7:42: The value of 'port' should be at least 1"
            ),
            Arguments.of(
                "- jms.consume:\n    queues: [ q ]\n    connection: { provider: ibmmq, transportType: direct }",
                "7:17: The connection of the provider 'ibmmq' is not valid: The transport type 'direct' is unknown, " +
                        "expected: client, bindings"
            ),
            Arguments.of(
                "- jms.consume:\n    queues: [ q ]\n    connection: { provider: sqs, options: { visibility: \"10\" } }",
                "7:17: The connection of the provider 'sqs' is not valid: The option 'visibility' is not supported, " +
                        "expected: numberOfMessagesToPrefetch"
            ),
            // Consumer.
            Arguments.of(
                "- jms.consume:\n    queues: [ q ]",
                "6:5: The property 'connection' is missing, and the scenario has no default JMS connection"
            ),
            Arguments.of(
                "- jms.consume:\n    $ACTIVEMQ",
                "6:5: One of the properties queues, topics is expected"
            ),
            Arguments.of(
                "- jms.consume:\n    $ACTIVEMQ\n    queues: [ q ]\n    topics: [ t ]",
                "8:5: Only one of the properties queues, topics is expected"
            ),
            Arguments.of(
                "- jms.consume:\n    $ACTIVEMQ\n    queues: []",
                "7:13: At least one name is expected in 'queues'"
            ),
            Arguments.of(
                "- jms.consume:\n    connection: { provider: sqs }\n    topics: [ t ]",
                "7:5: The provider 'sqs' does not support the topics"
            ),
            Arguments.of(
                "- jms.consume:\n    $ACTIVEMQ\n    queues: [ q ]\n    deserialize: xml",
                "8:18: The JMS deserializer 'xml' is unknown, expected: string, bytes, json, jsonNode"
            ),
            // Producer.
            Arguments.of(
                "$RETURNS\n- jms.produce:\n    $ACTIVEMQ\n    records: [ { value: v } ]",
                "8:16: One of the properties queue, topic is expected"
            ),
            Arguments.of(
                "$RETURNS\n- jms.produce:\n    $ACTIVEMQ\n    forEach: input\n    record: { queue: q, topic: t, value: v }",
                "9:25: Only one of the properties queue, topic is expected"
            ),
            Arguments.of(
                "$RETURNS\n- jms.produce:\n    $ACTIVEMQ\n    records: [ { queue: q, type: MAP, value: v } ]",
                "8:34: The message type 'MAP' is unknown, expected: TEXT, BYTES, OBJECT"
            ),
            Arguments.of(
                "$RETURNS\n- jms.produce:\n    $ACTIVEMQ\n    records: [ { queue: q } ]",
                "8:16: The property 'value' is missing"
            ),
            Arguments.of(
                "$RETURNS\n- jms.produce:\n    records: [ { queue: q, value: v } ]",
                "7:5: The property 'connection' is missing, and the scenario has no default JMS connection"
            )
        )
    }
}
