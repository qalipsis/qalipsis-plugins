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

import assertk.all
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.endsWith
import assertk.assertions.hasSize
import assertk.assertions.index
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import assertk.assertions.prop
import assertk.assertions.startsWith
import com.fasterxml.jackson.databind.JsonNode
import com.ibm.mq.jakarta.jms.MQConnectionFactory
import com.ibm.msg.client.jakarta.wmq.common.CommonConstants
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.scenario.ConfiguredScenarioSpecification
import io.qalipsis.api.scenario.descriptor.DescriptorException
import io.qalipsis.api.steps.StepMonitoringConfiguration
import io.qalipsis.core.scenario.descriptor.TestAssembler
import io.qalipsis.plugins.jakarta.consumer.JakartaConsumerStepSpecification
import io.qalipsis.plugins.jakarta.deserializer.JakartaJsonDeserializer
import io.qalipsis.plugins.jakarta.deserializer.JakartaStringDeserializer
import io.qalipsis.plugins.jakarta.destination.Queue
import io.qalipsis.plugins.jakarta.destination.Topic
import io.qalipsis.plugins.jakarta.producer.JakartaMessageType
import io.qalipsis.plugins.jakarta.producer.JakartaProducerRecord
import io.qalipsis.plugins.jakarta.producer.JakartaProducerStepSpecificationImpl
import jakarta.jms.Connection
import jakarta.jms.Session
import jakarta.jms.TextMessage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.apache.qpid.jms.JmsConnectionFactory
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.io.Serializable
import org.apache.activemq.ActiveMQConnectionFactory as ActiveMqClassicConnectionFactory
import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory as ArtemisConnectionFactory

/**
 * Verifies the binding of the Jakarta steps written in declarative scenarios, and the creation of the connection
 * factories of the providers.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class JakartaBindersTest {

    private val context = mockk<StepContext<*, *>>(relaxed = true) {
        every { minionId } returns "minion-1"
    }

    @Test
    fun `should bind a consumer of queues with all its options`() {
        val step = consumer(
            """
            - jakarta.consume:
                connection:
                  provider: Artemis
                  url: tcp://broker:61617
                  username: user
                  password: "{{ secret('jakarta.password') }}"
                queues: [ orders, invoices ]
                session: { transacted: false, acknowledgeMode: DUPS_OK_ACKNOWLEDGE }
                deserialize: jsonNode
                monitoring: { events: true, meters: false }
            """
        )

        assertThat(step).all {
            transform { it.configuration.queues }.containsExactly("orders", "invoices")
            transform { it.configuration.topics }.hasSize(0)
            transform { it.configuration.queueConnectionFactory }.isNotNull()
            transform { it.configuration.topicConnectionFactory }.isNull()
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
            transform { it.valueDeserializer }.isInstanceOf<JakartaJsonDeserializer<*>>()
        }
        val connection = mockk<Connection>(relaxed = true)
        step.configuration.sessionFactory(connection)
        verify { connection.createSession(false, Session.DUPS_OK_ACKNOWLEDGE) }
    }

    @Test
    fun `should bind a consumer of topics with the defaults of the scenario`() {
        val step = consumer(
            load = "- jakarta.consume: { topics: [ news ], deserialize: bytes }",
            scenario = "defaults: { jakarta: { connection: { provider: activemq }, session: { transacted: true }, " +
                    "monitoring: { meters: false } } }"
        )

        assertThat(step).all {
            transform { it.configuration.topics }.containsExactly("news")
            transform { it.configuration.topicConnectionFactory }.isNotNull()
            transform { it.configuration.queueConnectionFactory }.isNull()
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
            transform { it.valueDeserializer }.isSameInstanceAs(JakartaBytesDeserializer)
        }
        val connection = mockk<Connection>(relaxed = true)
        step.configuration.sessionFactory(connection)
        verify { connection.createSession(true, Session.AUTO_ACKNOWLEDGE) }
    }

    @Test
    fun `should consume texts when no deserializer is set and create a deserializer from its class`() {
        val text = mockk<TextMessage> { every { this@mockk.text } returns "the-text" }

        val defaultStep = consumer("- jakarta.consume: { connection: { provider: amqp }, queues: [ orders ] }")
        val classStep = consumer(
            "- jakarta.consume: { connection: { provider: amqp }, queues: [ orders ], " +
                    "deserialize: ${JakartaStringDeserializer::class.qualifiedName} }"
        )

        assertThat(defaultStep.valueDeserializer.deserialize(text)).isEqualTo("the-text")
        assertThat(classStep.valueDeserializer).isInstanceOf<JakartaStringDeserializer>()
        assertThat(JakartaBytesDeserializer.deserialize(text).decodeToString()).isEqualTo("the-text")
    }

    @Test
    fun `should bind a producer with a literal list of records and all its options`() = runTest {
        val step = producer(
            """
            - jakarta.produce:
                connection: { provider: artemis, url: tcp://broker:61617, clientId: the-client }
                session: { acknowledgeMode: CLIENT_ACKNOWLEDGE }
                records:
                  - { queue: "orders-{{ input.country }}", value: "order-{{ input.id }}" }
                  - { topic: news, type: bytes, value: "{{ context.minionId }}" }
                  - { queue: archive, type: OBJECT, value: { id: "{{ input.id }}", tags: [ a, b ] } }
                  - { queue: json, value: "{{ input }}" }
                  - { queue: bytes, value: "{{ b'raw' }}" }
                producers: 3
                monitoring: { events: true, meters: false }
            """
        )

        assertThat(step).all {
            transform { it.producersCount }.isEqualTo(3)
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
        }
        val connection = mockk<Connection>(relaxed = true)
        step.sessionFactory(connection)
        verify { connection.createSession(false, Session.CLIENT_ACKNOWLEDGE) }
        val records = step.recordsFactory(context, mapOf("id" to 12, "country" to "fr"))
        assertThat(records).all {
            hasSize(5)
            index(0).isEqualTo(JakartaProducerRecord(Queue("orders-fr"), JakartaMessageType.TEXT, "order-12"))
            index(1).all {
                prop(JakartaProducerRecord::destination).isEqualTo(Topic("news"))
                prop(JakartaProducerRecord::messageType).isEqualTo(JakartaMessageType.BYTES)
                transform { (it.value as ByteArray).decodeToString() }.isEqualTo("minion-1")
            }
            index(2).all {
                prop(JakartaProducerRecord::messageType).isEqualTo(JakartaMessageType.OBJECT)
                prop(JakartaProducerRecord::value).isInstanceOf<Serializable>()
                    .isEqualTo(linkedMapOf("id" to 12L, "tags" to arrayListOf("a", "b")))
            }
            index(3).isEqualTo(JakartaProducerRecord(Queue("json"), JakartaMessageType.TEXT, """{"id":12,"country":"fr"}"""))
            index(4).all {
                prop(JakartaProducerRecord::messageType).isEqualTo(JakartaMessageType.BYTES)
                transform { (it.value as ByteArray).decodeToString() }.isEqualTo("raw")
            }
        }
    }

    @Test
    fun `should bind a producer creating a record for each item, with the defaults of the scenario`() = runTest {
        val step = producer(
            load = """
            - jakarta.produce:
                forEach: input.ids
                as: id
                record: { queue: orders, value: "text-{{ id }}" }
            """,
            scenario = "defaults: { jakarta: { connection: { provider: amqp, clientId: the-client }, monitoring: { meters: false } } }"
        )

        assertThat(step).all {
            transform { it.producersCount }.isEqualTo(1)
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
        }
        assertThat(step.recordsFactory(context, mapOf("ids" to listOf(1, 2))).map { it.value }).containsExactly("text-1", "text-2")
    }

    @Test
    fun `should create the connection factory of ActiveMQ Classic with the options in the URL`() {
        val connection = defaultConnection(
            "{ provider: activemq, url: 'tcp://broker:61617', options: { jms.useAsyncSend: 'true' }, username: user, " +
                    "password: \"{{ secret('jakarta.password') }}\", clientId: the-client }"
        )

        assertThat(connection).all {
            prop(DeclaredConnection::provider).isSameInstanceAs(ActiveMqProvider)
            prop(DeclaredConnection::username).isEqualTo("user")
            prop(DeclaredConnection::password).isEqualTo(PASSWORD)
            prop(DeclaredConnection::clientId).isEqualTo("the-client")
            prop(DeclaredConnection::factory).isInstanceOf<ActiveMqClassicConnectionFactory>().all {
                transform { it.brokerURL }.startsWith("tcp://broker:61617")
                transform { it.isUseAsyncSend }.isTrue()
            }
        }
    }

    @Test
    fun `should create the connection factory of ActiveMQ Artemis with the options in the URL`() {
        val connection = defaultConnection("{ provider: artemis, options: { consumerWindowSize: '0' } }")

        assertThat(connection.factory).isInstanceOf<ArtemisConnectionFactory>().all {
            transform { it.consumerWindowSize }.isEqualTo(0)
            transform { it.toURI().toString() }.startsWith("tcp://localhost:61616")
        }
    }

    @Test
    fun `should create the connection factory of AMQP with the options in the URL`() {
        val connection = defaultConnection(
            "{ provider: amqp, url: 'amqp://broker:5673', options: { jms.closeTimeout: '5000' }, " +
                    "password: \"{{ config('jakarta.password') }}\" }"
        )

        assertThat(connection.password).isEqualTo(PASSWORD)
        assertThat(connection.factory).isInstanceOf<JmsConnectionFactory>().all {
            transform { it.remoteURI }.isEqualTo("amqp://broker:5673")
            transform { it.closeTimeout }.isEqualTo(5000L)
        }
    }

    @Test
    fun `should create the connection factory of IBM MQ with its properties`() {
        val connection = defaultConnection(
            "{ provider: ibmmq, host: mq.local, port: 1415, queueManager: QM1, channel: DEV.APP.SVRCONN, " +
                    "transportType: CLIENT, sslCipherSuite: TLS_AES_128_GCM_SHA256, options: { XMSC_WMQ_APPNAME: qalipsis } }"
        )

        assertThat(connection.factory).isInstanceOf<MQConnectionFactory>().all {
            transform { it.hostName to it.port }.isEqualTo("mq.local" to 1415)
            transform { it.queueManager to it.channel }.isEqualTo("QM1" to "DEV.APP.SVRCONN")
            transform { it.transportType }.isEqualTo(CommonConstants.WMQ_CM_CLIENT)
            transform { it.sslCipherSuite }.isEqualTo("TLS_AES_128_GCM_SHA256")
            transform { it.getStringProperty("XMSC_WMQ_APPNAME") }.isEqualTo("qalipsis")
        }
    }

    @Test
    fun `should create the connection factory of Amazon SQS when the Java runtime supports its library`() {
        val connection = "{ provider: sqs, region: eu-west-1, endpoint: 'http://localhost:4566', accessKeyId: key, " +
                "secretAccessKey: \"{{ secret('jakarta.password') }}\", options: { numberOfMessagesToPrefetch: '5' } }"
        if (Runtime.version().feature() >= SQS_JAVA_VERSION) {
            assertThat(defaultConnection(connection).factory::class.qualifiedName)
                .isEqualTo("com.amazon.sqs.javamessaging.SQSConnectionFactory")
        } else {
            val exception = assertThrows<DescriptorException> { defaultConnection(connection) }
            assertThat(exception.message!!).startsWith(
                "test.yaml:3:64: The library com.amazonaws:amazon-sqs-java-messaging-lib of the provider 'sqs' " +
                        "cannot be loaded by this Java runtime"
            )
        }
    }

    @Test
    fun `should refuse the topics and the unknown options of Amazon SQS`() {
        assumeTrue(Runtime.version().feature() >= SQS_JAVA_VERSION)

        assertThat(assertThrows<DescriptorException> {
            assembler.assemble(load = "- jakarta.consume: { connection: { provider: sqs }, topics: [ news ] }")
        }.message!!).endsWith(": The provider 'sqs' does not support topics")
        assertThat(assertThrows<DescriptorException> {
            assembler.assemble(load = "- jakarta.consume: { connection: { provider: sqs, options: { other: '1' } }, queues: [ a ] }")
        }.message!!).endsWith(
            ": The option 'other' is not supported by the provider 'sqs', expected: numberOfMessagesToPrefetch"
        )
    }

    @Test
    fun `should explain which library a provider requires when it is missing`() {
        val provider = object : ConnectionFactoryProvider by ArtemisProvider {
            override val probe = "org.example.MissingConnectionFactory"
        }

        assertThat(provider.unavailability()).isEqualTo(
            "The provider 'artemis' requires the library org.apache.activemq:artemis-jakarta-client, " +
                    "add it to the dependencies of the scenario"
        )
        assertThat(ArtemisProvider.unavailability()).isNull()
    }

    @ParameterizedTest
    @MethodSource("errors")
    fun `should refuse a wrong usage with its location`(load: String, message: String) {
        val exception = assertThrows<DescriptorException> { assembler.assemble(load = load.trimIndent()) }

        assertThat(exception.message).isEqualTo("test.yaml:$message")
    }

    private fun consumer(load: String, scenario: String = ""): JakartaConsumerStepSpecification<*> =
        assembler.assemble(scenario = scenario, load = load.trimIndent()).rootSteps.single()
            as JakartaConsumerStepSpecification<*>

    /**
     * Binds the producer of [load], after a step returning a constant.
     */
    @Suppress("UNCHECKED_CAST")
    private fun producer(load: String, scenario: String = ""): JakartaProducerStepSpecificationImpl<Any?> =
        assembler.assemble(scenario = scenario, load = "$RETURNS\n${load.trimIndent()}").rootSteps.single().nextSteps.single()
            as JakartaProducerStepSpecificationImpl<Any?>

    /**
     * Returns the connection declared in the defaults of a scenario.
     */
    private fun defaultConnection(connection: String): DeclaredConnection {
        val scenario: ConfiguredScenarioSpecification =
            assembler.assemble(scenario = "defaults: { jakarta: { connection: $connection } }")
        return defaultConnection(scenario)!!
    }

    companion object {

        private lateinit var assembler: TestAssembler

        private const val RETURNS = "- returns: { value: 1 }"

        private const val PASSWORD = "the-password"

        /**
         * Version of Java required by the client library of Amazon SQS for Jakarta.
         */
        private const val SQS_JAVA_VERSION = 17

        @BeforeAll
        @JvmStatic
        fun start() {
            assembler = TestAssembler("qalipsis.secrets.jakarta.password" to PASSWORD, "jakarta.password" to PASSWORD)
        }

        @AfterAll
        @JvmStatic
        fun close() {
            assembler.close()
        }

        @JvmStatic
        fun errors() = listOf(
            Arguments.of(
                "- jakarta.consume: { connection: { provider: kafka }, queues: [ a ] }",
                "5:46: The provider 'kafka' is unknown, expected: activemq, artemis, ibmmq, amqp, sqs"
            ),
            Arguments.of(
                "- jakarta.consume: { connection: { provider: artemis, region: eu-west-1 }, queues: [ a ] }",
                "5:55: The property 'region' is not used by the provider 'artemis'"
            ),
            Arguments.of(
                "- jakarta.consume: { connection: { provider: artemis, password: secret }, queues: [ a ] }",
                "5:65: The value of 'password' should not be written in the scenario, use a secret or a configuration " +
                        "property, such as \"{{ secret('jakarta.password') }}\""
            ),
            Arguments.of(
                "- jakarta.consume: { connection: { provider: amqp, options: { jms.password: secret } }, queues: [ a ] }",
                "5:77: The value of 'jms.password' should not be written in the scenario, use a secret or a configuration " +
                        "property, such as \"{{ secret('jakarta.jms.password') }}\""
            ),
            Arguments.of(
                "- jakarta.consume: { connection: { provider: artemis, clientId: me }, queues: [ a ] }",
                "5:55: The client identifier of the consumers is set by the step"
            ),
            Arguments.of(
                "- jakarta.consume: { connection: { provider: artemis }, queues: [ a ], topics: [ b ] }",
                "5:20: Exactly one of queues, topics is expected"
            ),
            Arguments.of(
                "- jakarta.consume: { connection: { provider: artemis }, queues: [ ] }",
                "5:65: At least one destination is expected"
            ),
            Arguments.of(
                "- jakarta.consume: { queues: [ a ] }",
                "5:20: The property 'connection' is missing, in the step and in the defaults of the scenario"
            ),
            Arguments.of(
                "- jakarta.consume: { connection: { provider: artemis }, queues: [ a ], deserialize: xml }",
                "5:85: The Jakarta deserializer 'xml' is unknown, expected: string, bytes, json, jsonNode"
            ),
            Arguments.of(
                "- jakarta.consume: { connection: { provider: artemis }, queues: [ a ], deserialize: org.example.Missing }",
                "5:85: The deserializer 'org.example.Missing' cannot be created: org.example.Missing"
            ),
            Arguments.of(
                "- jakarta.consume: { connection: { provider: artemis }, queues: [ a ], session: { acknowledgeMode: NEVER } }",
                "5:100: The value 'NEVER' is not a valid AcknowledgeMode"
            ),
            Arguments.of(
                "$RETURNS\n- jakarta.produce: { records: [ { queue: a, value: b } ] }",
                "6:20: The property 'connection' is missing, in the step and in the defaults of the scenario"
            ),
            Arguments.of(
                "$RETURNS\n- jakarta.produce: { connection: { provider: artemis }, records: [ { value: b } ] }",
                "6:68: Exactly one of queue, topic is expected"
            ),
            Arguments.of(
                "$RETURNS\n- jakarta.produce: { connection: { provider: artemis }, record: { queue: a, topic: b, value: c } }",
                "6:65: Exactly one of queue, topic is expected"
            ),
            Arguments.of(
                "$RETURNS\n- jakarta.produce:\n    connection: { provider: artemis }\n    record: { queue: a, value: b }",
                "7:5: One of the properties records, forEach is expected"
            ),
            Arguments.of(
                "$RETURNS\n- jakarta.produce: { connection: { provider: artemis }, records: [ { queue: a, value: b } ], producers: 0 }",
                "6:105: The value of 'producers' should be at least 1"
            )
        )
    }
}
