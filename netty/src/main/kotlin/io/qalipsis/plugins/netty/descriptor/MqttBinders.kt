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
import com.fasterxml.jackson.databind.ObjectMapper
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
import io.qalipsis.api.scenario.descriptor.RecordsDeclaration
import io.qalipsis.api.scenario.descriptor.StepAnchor
import io.qalipsis.api.scenario.descriptor.StepBinder
import io.qalipsis.api.scenario.descriptor.atLeast
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.records
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.plugins.netty.mqtt.publisher.MqttPublishRecord
import io.qalipsis.plugins.netty.mqtt.publisher.spec.mqttPublish
import io.qalipsis.plugins.netty.mqtt.spec.MqttAuthentication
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
private const val VALUE = "value"
private const val TOPIC_NAME = "topicName"
private const val RETAINED_MESSAGE = "retainedMessage"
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
        authProperty()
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
            node[AUTH]?.asObject()?.let { auth -> auth { context.bindAuthentication(this, auth) } }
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
 * Binder of the step `netty.mqttPublish`, which publishes messages to topics of an MQTT broker and forwards the input
 * with the published records to the next step, see [mqttPublish].
 *
 * The messages are written as a literal list of records, or once for each item of a list returned by `forEach`.
 * Their fields are templates evaluated for each execution, with the variables `input` and `context`:
 *
 * ```yaml
 * - netty.mqttPublish:
 *     connect: { host: localhost, port: 1883 }
 *     clientName: my-publisher
 *     forEach: input.measures
 *     as: measure
 *     record: { topicName: "sensors/{{ measure.sensor }}", value: "{{ measure }}", qos: EXACTLY_ONCE }
 * - verify: input.records.size() == input.input.measures.size()
 * ```
 *
 * A `value` that is a text is sent unchanged, bytes are decoded in UTF-8, and any other value is sent as JSON.
 * The output has the received value under `input`, the published [MqttPublishRecord]s under `records`
 * and the counts of records and bytes under `meters`.
 */
@PluginComponent
internal class MqttPublishBinder : StepBinder {

    override val type = "netty.mqttPublish"

    override val placement = Placement.NEXT

    override val properties = properties {
        mqttConnectionProperty(CONNECT)
        value(CLIENT_NAME, String::class, "Identifier of the client for the broker", required = true)
        authProperty()
        value(PROTOCOL, MqttVersion::class, "Version of the MQTT protocol, defaults to MQTT_3_1_1")
        records(PUBLISH_RECORD, "Messages to publish")
        monitoring()
    }

    @Suppress("UNCHECKED_CAST")
    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val records = context.records(node, PUBLISH_RECORD, VARIABLES)!!
        return ((anchor as StepAnchor.Next).previous as StepSpecification<*, Any?, *>).netty().mqttPublish {
            node[CONNECT]?.let { connection -> connect { context.bindMqttConnection(this, connection.asObject()) } }
            clientName(context.value(node.required(CLIENT_NAME)))
            node[AUTH]?.asObject()?.let { auth -> auth { context.bindAuthentication(this, auth) } }
            context.value<MqttVersion>(node, PROTOCOL)?.let { protocol(it) }
            records { stepContext, input -> records.evaluate(stepContext.scope(input)).map(::publishRecord) }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }

    private fun publishRecord(fields: Map<String, Any?>) = MqttPublishRecord(
        value = text(fields[VALUE]),
        topicName = fields[TOPIC_NAME].toString(),
        qoS = fields[QOS]?.let { qos -> MqttQoS.values().first { it.name.equals(qos.toString(), ignoreCase = true) } }
            ?: MqttQoS.AT_LEAST_ONCE,
        retainedMessage = fields[RETAINED_MESSAGE]?.toString()?.toBooleanStrict() ?: true
    )

    private fun text(value: Any?): String = when (value) {
        null -> ""
        is String -> value
        is ByteArray -> value.toString(Charsets.UTF_8)
        else -> JSON.writeValueAsString(value)
    }

    private companion object {

        val JSON = ObjectMapper()

        val PUBLISH_RECORD = RecordsDeclaration {
            template(TOPIC_NAME, "Name of the topic to publish the message to", required = true)
            template(VALUE, "Content of the message: a text, bytes decoded in UTF-8, or any other value sent as JSON", required = true)
            template(QOS, "Quality of service: AT_MOST_ONCE, AT_LEAST_ONCE or EXACTLY_ONCE, defaults to AT_LEAST_ONCE")
            template(RETAINED_MESSAGE, "Whether the broker retains the message for the future subscribers, defaults to true")
        }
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

private fun PropertiesBuilder.authProperty() = obj(AUTH, "Authentication on the broker, defaults to none") {
    value(USERNAME, String::class, "Name of the user")
    value(PASSWORD, String::class, "Password of the user")
}

private fun BindingContext.bindAuthentication(authentication: MqttAuthentication, node: ObjectNode) {
    value<String>(node, USERNAME)?.let { authentication.username = it }
    value<String>(node, PASSWORD)?.let { authentication.password = it }
}
