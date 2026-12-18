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
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import com.fasterxml.jackson.databind.JsonNode
import io.qalipsis.api.messaging.deserializer.MessageJsonDeserializer
import io.qalipsis.api.scenario.descriptor.DescriptorException
import io.qalipsis.api.steps.StepMonitoringConfiguration
import io.qalipsis.core.scenario.descriptor.TestAssembler
import io.qalipsis.plugins.netty.mqtt.spec.MqttAuthentication
import io.qalipsis.plugins.netty.mqtt.spec.MqttConnectionConfiguration
import io.qalipsis.plugins.netty.mqtt.spec.MqttQoS
import io.qalipsis.plugins.netty.mqtt.spec.MqttVersion
import io.qalipsis.plugins.netty.mqtt.subscriber.deserializer.MqttByteArrayDeserializer
import io.qalipsis.plugins.netty.mqtt.subscriber.spec.MqttSubscribeStepSpecificationImpl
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

    @ParameterizedTest
    @MethodSource("errors")
    fun `should refuse a wrong usage with its location`(load: String, message: String) {
        val exception = assertThrows<DescriptorException> { assembler.assemble(load = load.trimIndent()) }

        assertThat(exception.message).isEqualTo("test.yaml:$message")
    }

    private fun bind(load: String, scenario: String = ""): MqttSubscribeStepSpecificationImpl<*> =
        assembler.assemble(scenario = scenario, load = load.trimIndent()).rootSteps.single()
            as MqttSubscribeStepSpecificationImpl<*>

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
            )
        )
    }
}
