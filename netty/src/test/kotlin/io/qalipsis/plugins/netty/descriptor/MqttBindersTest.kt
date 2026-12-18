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


package io.qalipsis.plugins.netty.descriptor

import assertk.all
import assertk.assertThat
import assertk.assertions.containsOnly
import assertk.assertions.hasSize
import assertk.assertions.index
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import com.fasterxml.jackson.databind.JsonNode
import io.mockk.every
import io.mockk.mockk
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.messaging.deserializer.MessageJsonDeserializer
import io.qalipsis.api.scenario.descriptor.DescriptorException
import io.qalipsis.api.steps.StepMonitoringConfiguration
import io.qalipsis.core.scenario.descriptor.TestAssembler
import io.qalipsis.plugins.netty.mqtt.publisher.MqttPublishRecord
import io.qalipsis.plugins.netty.mqtt.publisher.spec.MqttPublishStepSpecificationImpl
import io.qalipsis.plugins.netty.mqtt.spec.MqttAuthentication
import io.qalipsis.plugins.netty.mqtt.spec.MqttConnectionConfiguration
import io.qalipsis.plugins.netty.mqtt.spec.MqttQoS
import io.qalipsis.plugins.netty.mqtt.spec.MqttVersion
import io.qalipsis.plugins.netty.mqtt.subscriber.deserializer.MqttByteArrayDeserializer
import io.qalipsis.plugins.netty.mqtt.subscriber.spec.MqttSubscribeStepSpecificationImpl
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/**
 * Verifies the binding of the MQTT steps of netty written in declarative scenarios.
 */
internal class MqttBindersTest {

    private val context = mockk<StepContext<*, *>>(relaxed = true) {
        every { minionId } returns "minion-1"
    }

    @Test
    fun `should bind an MQTT subscriber with all its options`() {
        val step = bind(
            """
            - netty.mqttSubscribe:
                connect: { host: mqtt.local, port: 1884, reconnect: false }
                clientName: my-client
                auth: { username: user, password: pass }
                protocol: MQTT_5
                topicFilter: sensors/#
                qos: EXACTLY_ONCE
                concurrency: 4
                deserialize: jsonNode
                monitoring: { events: false, meters: true }
            """
        )

        assertThat(step).all {
            transform { it.mqttSubscribeConfiguration }.all {
                transform { it.connectionConfiguration }.isEqualTo(MqttConnectionConfiguration("mqtt.local", 1884, false))
                transform { it.client }.isEqualTo("my-client")
                transform { it.authentication }.isEqualTo(MqttAuthentication("user", "pass"))
                transform { it.protocol }.isEqualTo(MqttVersion.MQTT_5)
                transform { it.topic }.isEqualTo("sensors/#")
                transform { it.subscribeQoS }.isEqualTo(MqttQoS.EXACTLY_ONCE)
                transform { it.concurrency }.isEqualTo(4)
            }
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = false, meters = true))
        }
        assertThat(step.mqttSubscribeConfiguration.valueDeserializer.deserialize("""{"id":1}""".toByteArray()))
            .isInstanceOf<JsonNode>().transform { it["id"].asInt() }.isEqualTo(1)
    }

    @Test
    fun `should bind an MQTT subscriber with the defaults of the DSL and the scenario`() {
        val step = bind(
            load = """
            - netty.mqttSubscribe:
                connect: { port: 1884 }
                clientName: my-client
                topicFilter: sensors/#
                deserialize: json
            """,
            scenario = "defaults: { netty: { mqttConnection: { host: mqtt.local, reconnect: false }, monitoring: { events: false } } }"
        )

        assertThat(step).all {
            transform { it.mqttSubscribeConfiguration }.all {
                transform { it.connectionConfiguration }.isEqualTo(MqttConnectionConfiguration("mqtt.local", 1884, false))
                transform { it.authentication }.isEqualTo(MqttAuthentication())
                transform { it.protocol to it.subscribeQoS }.isEqualTo(MqttVersion.MQTT_3_1_1 to MqttQoS.AT_LEAST_ONCE)
                transform { it.concurrency }.isEqualTo(2)
                transform { it.valueDeserializer }.isInstanceOf<MessageJsonDeserializer<*>>()
            }
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = false, meters = true))
        }
    }

    @Test
    fun `should receive bytes when no deserializer is set`() {
        val step = bind("- netty.mqttSubscribe: { clientName: my-client, topicFilter: sensors }")

        assertThat(step.mqttSubscribeConfiguration).all {
            transform { it.valueDeserializer }.isInstanceOf<MqttByteArrayDeserializer>()
            transform { it.connectionConfiguration }.isEqualTo(MqttConnectionConfiguration())
        }
    }

    @Test
    fun `should bind an MQTT publisher with a literal list of records and all its options`() = runTest {
        val step = publish(
            """
            - netty.mqttPublish:
                connect: { host: mqtt.local, port: 1884, reconnect: false }
                clientName: my-publisher
                auth: { username: user, password: pass }
                protocol: MQTT_5
                records:
                  - topicName: "sensors/{{ input.sensor }}"
                    value: "{{ input.celsius }}"
                    qos: EXACTLY_ONCE
                    retainedMessage: false
                  - { topicName: archive, value: "{{ input }}" }
                  - { topicName: minions, value: "{{ context.minionId }}", qos: "{{ input.qos }}" }
                monitoring: { events: true, meters: false }
            """
        )

        assertThat(step).all {
            transform { it.mqttPublishConfiguration }.all {
                transform { it.connectionConfiguration }.isEqualTo(MqttConnectionConfiguration("mqtt.local", 1884, false))
                transform { it.client }.isEqualTo("my-publisher")
                transform { it.authentication }.isEqualTo(MqttAuthentication("user", "pass"))
                transform { it.protocol }.isEqualTo(MqttVersion.MQTT_5)
            }
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
        }
        val input = mapOf("sensor" to "s1", "celsius" to 21, "qos" to "at_most_once")
        assertThat(step.mqttPublishConfiguration.recordsFactory(context, input)).all {
            hasSize(3)
            index(0).isEqualTo(MqttPublishRecord("21", "sensors/s1", MqttQoS.EXACTLY_ONCE, retainedMessage = false))
            index(1).isEqualTo(MqttPublishRecord("""{"sensor":"s1","celsius":21,"qos":"at_most_once"}""", "archive"))
            index(2).isEqualTo(MqttPublishRecord("minion-1", "minions", MqttQoS.AT_MOST_ONCE))
        }
    }

    @Test
    fun `should bind an MQTT publisher creating a record for each item, with the defaults of the scenario`() = runTest {
        val step = publish(
            load = """
            - netty.mqttPublish:
                clientName: my-publisher
                forEach: input.sensors
                record: { topicName: "sensors/{{ item }}", value: "{{ item }}" }
            """,
            scenario = "defaults: { netty: { mqttConnection: { host: mqtt.local }, monitoring: { events: false } } }"
        )

        assertThat(step).all {
            transform { it.mqttPublishConfiguration }.all {
                transform { it.connectionConfiguration }.isEqualTo(MqttConnectionConfiguration("mqtt.local"))
                transform { it.authentication }.isEqualTo(MqttAuthentication())
                transform { it.protocol }.isEqualTo(MqttVersion.MQTT_3_1_1)
            }
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = false, meters = true))
        }
        assertThat(step.mqttPublishConfiguration.recordsFactory(context, mapOf("sensors" to listOf("s1", "s2"))))
            .containsOnly(MqttPublishRecord("s1", "sensors/s1"), MqttPublishRecord("s2", "sensors/s2"))
    }

    @ParameterizedTest
    @MethodSource("errors")
    fun `should refuse a wrong usage with its location`(load: String, message: String) {
        val exception = assertThrows<DescriptorException> { assembler.assemble(load = load.trimIndent()) }

        assertThat(exception.message).isEqualTo("test.yaml:$message")
    }

    private fun bind(load: String, scenario: String = ""): MqttSubscribeStepSpecificationImpl<*> =
        assembler.assemble(scenario = scenario, load = load.trimIndent()).rootSteps.single()
            as MqttSubscribeStepSpecificationImpl<*>

    /**
     * Binds the publisher of [load], after a step returning a constant.
     */
    @Suppress("UNCHECKED_CAST")
    private fun publish(load: String, scenario: String = ""): MqttPublishStepSpecificationImpl<Any?> =
        assembler.assemble(scenario = scenario, load = "$RETURNS\n${load.trimIndent()}").rootSteps.single().nextSteps.single()
            as MqttPublishStepSpecificationImpl<Any?>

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

        private const val SUBSCRIBE = "- netty.mqttSubscribe:\n    clientName: my-client\n    topicFilter: sensors\n"

        private const val RETURNS = "- returns: { value: 1 }"

        private const val PUBLISH = "$RETURNS\n- netty.mqttPublish:\n    clientName: my-client\n"

        @JvmStatic
        fun errors() = listOf(
            Arguments.of(
                "$SUBSCRIBE    deserialize: xml",
                "8:18: The MQTT deserializer 'xml' is unknown, expected: bytes, string, json, jsonNode"
            ),
            Arguments.of(
                "$SUBSCRIBE    connect: { port: 70000 }",
                "8:22: The value of 'port' should be at most 65535"
            ),
            Arguments.of(
                "$SUBSCRIBE    concurrency: 0",
                "8:18: The value of 'concurrency' should be at least 1"
            ),
            Arguments.of(
                "$PUBLISH    forEach: input.sensors\n    records: [ { topicName: sensors, value: text } ]",
                "8:5: The properties 'records' and 'forEach' cannot be used together"
            ),
            Arguments.of(
                "$PUBLISH    records: [ { value: text } ]",
                "8:16: The property 'topicName' is missing"
            ),
            Arguments.of(
                "$PUBLISH    records: [ { topicName: sensors, value: text } ]\n    connect: { port: 0 }",
                "9:22: The value of 'port' should be at least 1"
            )
        )
    }
}
