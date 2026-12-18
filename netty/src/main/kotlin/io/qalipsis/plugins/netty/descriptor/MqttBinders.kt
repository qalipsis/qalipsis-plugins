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

import com.fasterxml.jackson.databind.JsonNode
import io.qalipsis.api.annotations.PluginComponent
import io.qalipsis.api.messaging.deserializer.MessageDeserializer
import io.qalipsis.api.messaging.deserializer.MessageJsonDeserializer
import io.qalipsis.api.messaging.deserializer.MessageStringDeserializer
import io.qalipsis.api.scenario.descriptor.AliasCategory
import io.qalipsis.api.scenario.descriptor.AliasProvider
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.Placement
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder.Companion.MONITORING
import io.qalipsis.api.scenario.descriptor.StepAnchor
import io.qalipsis.api.scenario.descriptor.StepBinder
import io.qalipsis.api.scenario.descriptor.atLeast
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.plugins.netty.mqtt.spec.MqttConnectionConfiguration
import io.qalipsis.plugins.netty.mqtt.spec.MqttQoS
import io.qalipsis.plugins.netty.mqtt.spec.MqttVersion
import io.qalipsis.plugins.netty.mqtt.subscriber.deserializer.MqttByteArrayDeserializer
import io.qalipsis.plugins.netty.mqtt.subscriber.spec.mqttSubscribe
import io.qalipsis.plugins.netty.netty

private const val RECONNECT = "reconnect"
private const val CLIENT_NAME = "clientName"
private const val AUTH = "auth"
private const val USERNAME = "username"
private const val PASSWORD = "password"
private const val PROTOCOL = "protocol"
private const val TOPIC_FILTER = "topicFilter"
private const val QOS = "qos"
private const val CONCURRENCY = "concurrency"
private const val DESERIALIZE = "deserialize"
internal const val MQTT_CONNECTION = "mqttConnection"
private const val MAX_PORT = 65535

/**
 * Binder of the step `netty.mqttSubscribe`, which subscribes to the topics of an MQTT broker and forwards each received
 * message to the next step, see [mqttSubscribe].
 *
 * ```yaml
 * - netty.mqttSubscribe:
 *     connect: { host: localhost, port: 1883 }
 *     clientName: my-subscriber
 *     topicFilter: sensors/+/temperature
 *     qos: AT_LEAST_ONCE
 *     deserialize: json
 * - verify: input.value.celsius < 100
 * ```
 *
 * The output is a record with the deserialized message under `value`, and `topicName`, `packetId`, `offset`,
 * `consumedTimestamp` and `properties`.
 */
@PluginComponent
internal class MqttSubscribeBinder : StepBinder {

    override val type = "netty.mqttSubscribe"

    override val placement = Placement.ROOT

    override val properties = properties {
        mqttConnectionProperty(CONNECT)
        value(CLIENT_NAME, String::class, "Identifier of the client for the broker", required = true)
        obj(AUTH, "Authentication on the broker, defaults to none") {
            value(USERNAME, String::class, "Name of the user")
            value(PASSWORD, String::class, "Password of the user")
        }
        value(PROTOCOL, MqttVersion::class, "Version of the MQTT protocol, defaults to MQTT_3_1_1")
        value(TOPIC_FILTER, String::class, "Filter of the topics to subscribe to, accepting the wildcards + and #", required = true)
        value(QOS, MqttQoS::class, "Quality of service of the subscription, defaults to AT_LEAST_ONCE")
        value(CONCURRENCY, Int::class, "Number of threads receiving the messages, defaults to 2")
        value(DESERIALIZE, String::class, "Deserializer of the messages: bytes, string, json or jsonNode, defaults to bytes")
        monitoring()
    }

    @Suppress("UNCHECKED_CAST")
    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val deserializer = node[DESERIALIZE]?.let { context.alias(MQTT_DESERIALIZER, it) as MessageDeserializer<Any> }
        val step = (anchor as StepAnchor.Root).scenario.netty().mqttSubscribe {
            node[CONNECT]?.let { connection -> connect { context.bindMqttConnection(this, connection.asObject()) } }
            clientName(context.value(node.required(CLIENT_NAME)))
            node[AUTH]?.asObject()?.let { auth ->
                auth {
                    context.value<String>(auth, USERNAME)?.let { username = it }
                    context.value<String>(auth, PASSWORD)?.let { password = it }
                }
            }
            context.value<MqttVersion>(node, PROTOCOL)?.let { protocol(it) }
            topicFilter(context.value(node.required(TOPIC_FILTER)))
            context.value<MqttQoS>(node, QOS)?.let { qoS(it) }
            context.atLeast(node, CONCURRENCY, 1)?.let { concurrency(it) }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
        return deserializer?.let { step.deserialize(it) } ?: step
    }
}

/**
 * Deserializers of the messages received from MQTT.
 */
internal val MQTT_DESERIALIZER = AliasCategory("MQTT deserializer", MessageDeserializer::class)

/**
 * Aliases of the [MQTT_DESERIALIZER]s: `bytes` (unchanged), `string` (UTF-8), `json` (maps, lists and values)
 * and `jsonNode` (Jackson tree).
 */
@PluginComponent
internal class MqttDeserializerAliasProvider : AliasProvider<MessageDeserializer<*>> {

    override val category = MQTT_DESERIALIZER

    override val aliases = mapOf<String, MessageDeserializer<*>>(
        "bytes" to MqttByteArrayDeserializer(),
        "string" to MessageStringDeserializer(),
        "json" to MessageJsonDeserializer(Any::class),
        "jsonNode" to MessageJsonDeserializer(JsonNode::class)
    )
}

internal fun PropertiesBuilder.mqttConnectionProperty(name: String) = obj(name, "Connection to the MQTT broker") {
    value(HOST, String::class, "Host name or IP address of the broker, defaults to localhost")
    value(PORT, Int::class, "Port of the broker, defaults to 1883")
    value(RECONNECT, Boolean::class, "Reconnects when the connection is closed, defaults to true")
}

/**
 * Sets the options of the connection that are present in [node], keeping the others unchanged: they may come from
 * the defaults of the scenario.
 */
internal fun BindingContext.bindMqttConnection(configuration: MqttConnectionConfiguration, node: ObjectNode) {
    value<String>(node, HOST)?.let { configuration.host = it }
    atLeast(node, PORT, 1)?.let { port ->
        if (port > MAX_PORT) throw node.required(PORT).error("The value of '$PORT' should be at most $MAX_PORT")
        configuration.port = port
    }
    value<Boolean>(node, RECONNECT)?.let { configuration.reconnect = it }
}
