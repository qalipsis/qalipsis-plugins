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

import assertk.assertThat
import assertk.assertions.containsOnly
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import io.netty.buffer.ByteBufUtil
import io.qalipsis.plugins.netty.NativeTransportUtils
import io.qalipsis.plugins.netty.mqtt.DEFAULT_MQTT_PORT
import io.qalipsis.plugins.netty.mqtt.MOSQUITTO_MQTT_IMAGE
import io.qalipsis.plugins.netty.mqtt.MqttClient
import io.qalipsis.plugins.netty.mqtt.MqttClientOptions
import io.qalipsis.plugins.netty.mqtt.MqttSubscriber
import io.qalipsis.plugins.netty.mqtt.spec.MqttAuthentication
import io.qalipsis.plugins.netty.mqtt.spec.MqttConnectionConfiguration
import io.qalipsis.plugins.netty.mqtt.spec.MqttVersion
import io.qalipsis.runtime.test.QalipsisTestRunner
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.HostPortWaitStrategy
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import kotlin.math.pow

/**
 * Runs the declarative MQTT scenarios of the folder `scenarios`, equivalent to the Kotlin scenarios of
 * the MQTT subscriber and publisher.
 */
@Testcontainers
internal class MqttDeclarativeScenarioIntegrationTest {

    private lateinit var client: MqttClient

    @BeforeEach
    fun setUp() {
        client = MqttClient(
            MqttClientOptions(
                connectionConfiguration = MqttConnectionConfiguration(container.host, port),
                authentication = MqttAuthentication(),
                clientId = "clientName",
                protocolVersion = MqttVersion.MQTT_3_1_1
            ),
            NativeTransportUtils.getEventLoopGroup()
        )
    }

    @AfterEach
    fun tearDown() {
        client.close()
    }

    @Test
    @Timeout(30)
    fun `should run the declarative subscriber scenario with the string deserializer`() {
        client.publish("test", "10".toByteArray())

        assertThat(run("yaml-subscriber-mqtt-string-deserializer")).isEqualTo(0)
    }

    @Test
    @Timeout(30)
    fun `should fail when the verification of the received message fails`() {
        client.publish("test/unexpected", "11".toByteArray())

        assertThat(run("yaml-subscriber-mqtt-string-deserializer", "netty.mqtt.topic=test/unexpected")).isNotEqualTo(0)
    }

    @Test
    @Timeout(30)
    fun `should run the declarative subscriber scenario with the JSON deserializer`() {
        client.publish("test/json", """{"id":"1"}""".toByteArray())

        assertThat(run("yaml-subscriber-mqtt-json-deserializer")).isEqualTo(0)
    }

    @Test
    @Timeout(30)
    fun `should run the declarative subscriber scenario receiving bytes`() {
        client.publish("test/bytearray", "30".toByteArray())

        assertThat(run("yaml-subscriber-mqtt-bytearray-deserializer")).isEqualTo(0)
    }

    @Test
    @Timeout(30)
    fun `should run the declarative subscriber scenario with the defaults of the scenario`() {
        client.publish("test/defaults", "40".toByteArray())

        assertThat(run("yaml-subscriber-mqtt-with-defaults")).isEqualTo(0)
    }

    @Test
    @Timeout(30)
    fun `should run the declarative publisher scenario forwarding a received message`() {
        client.publish("test/publish", "10".toByteArray())

        assertThat(run("yaml-publisher-mqtt")).isEqualTo(0)
        assertThat(retainedMessages("publisher/topic", 1)).isEqualTo(mapOf("publisher/topic" to "10"))
    }

    @Test
    @Timeout(30)
    fun `should run the declarative publisher scenario creating a record for each item`() {
        assertThat(run("yaml-publisher-mqtt-for-each")).isEqualTo(0)
        assertThat(retainedMessages("publisher/each/#", 2).entries.map { it.key to it.value })
            .containsOnly("publisher/each/s1" to "value-s1", "publisher/each/s2" to "value-s2")
    }

    @Test
    @Timeout(30)
    fun `should fail when the verification of the published records fails`() {
        assertThat(run("yaml-publisher-mqtt-for-each", "netty.mqtt.expected.count=3")).isNotEqualTo(0)
    }

    /**
     * Subscribes to [topicFilter] and returns the content of the [count] first messages retained by the broker,
     * by topic.
     */
    private fun retainedMessages(topicFilter: String, count: Int): Map<String, String> {
        val messages = ConcurrentHashMap<String, String>()
        val latch = CountDownLatch(count)
        client.subscribe(MqttSubscriber(topicFilter) {
            messages[it.variableHeader().topicName()] = ByteBufUtil.getBytes(it.payload()).decodeToString()
            latch.countDown()
        })
        latch.await()
        return messages
    }

    private fun run(scenario: String, vararg configuration: String) =
        QalipsisTestRunner.withScenarios(scenario).withEnvironments("scenario")
            .withConfiguration("netty.mqtt.host=${container.host}", "netty.mqtt.port=$port", *configuration)
            .execute()

    private val port get() = container.getMappedPort(DEFAULT_MQTT_PORT)

    companion object {

        @Container
        @JvmStatic
        private val container = GenericContainer<Nothing>(MOSQUITTO_MQTT_IMAGE).apply {
            withExposedPorts(DEFAULT_MQTT_PORT)
            withCreateContainerCmdModifier {
                it.hostConfig!!.withMemory(256 * 1024.0.pow(2).toLong()).withCpuCount(2)
            }
            waitingFor(HostPortWaitStrategy())
        }
    }
}
