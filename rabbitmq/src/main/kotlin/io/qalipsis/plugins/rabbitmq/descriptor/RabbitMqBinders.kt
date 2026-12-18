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

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.rabbitmq.client.AMQP
import io.qalipsis.api.annotations.PluginComponent
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.messaging.deserializer.MessageDeserializer
import io.qalipsis.api.messaging.deserializer.MessageJsonDeserializer
import io.qalipsis.api.messaging.deserializer.MessageStringDeserializer
import io.qalipsis.api.scenario.ConfigurableScenarioSpecification
import io.qalipsis.api.scenario.descriptor.AliasCategory
import io.qalipsis.api.scenario.descriptor.AliasProvider
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.Placement
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder.Companion.MONITORING
import io.qalipsis.api.scenario.descriptor.RecordsDeclaration
import io.qalipsis.api.scenario.descriptor.ScenarioDefaultsBinder
import io.qalipsis.api.scenario.descriptor.StepAnchor
import io.qalipsis.api.scenario.descriptor.StepBinder
import io.qalipsis.api.scenario.descriptor.atLeast
import io.qalipsis.api.scenario.descriptor.expression.EvaluationScope
import io.qalipsis.api.scenario.descriptor.expression.StepContextView
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.records
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.plugins.rabbitmq.configuration.RabbitMqConnectionConfiguration
import io.qalipsis.plugins.rabbitmq.configuration.defaults
import io.qalipsis.plugins.rabbitmq.consumer.consume
import io.qalipsis.plugins.rabbitmq.producer.RabbitMqProducerRecord
import io.qalipsis.plugins.rabbitmq.producer.produce
import io.qalipsis.plugins.rabbitmq.rabbitmq
import kotlinx.coroutines.ExperimentalCoroutinesApi

private const val CONNECTION = "connection"
private const val HOST = "host"
private const val PORT = "port"
private const val USERNAME = "username"
private const val PASSWORD = "password"
private const val VIRTUAL_HOST = "virtualHost"
private const val CLIENT_PROPERTIES = "clientProperties"
private const val QUEUE = "queue"
private const val PREFETCH_COUNT = "prefetchCount"
private const val CONCURRENCY = "concurrency"
private const val DESERIALIZE = "deserialize"
private const val EXCHANGE = "exchange"
private const val ROUTING_KEY = "routingKey"
private const val VALUE = "value"
private const val PROPERTIES = "properties"
private const val CONTENT_TYPE = "contentType"
private const val CONTENT_ENCODING = "contentEncoding"
private const val HEADERS = "headers"
private const val DELIVERY_MODE = "deliveryMode"
private const val PRIORITY = "priority"
private const val CORRELATION_ID = "correlationId"
private const val REPLY_TO = "replyTo"
private const val EXPIRATION = "expiration"
private const val MESSAGE_ID = "messageId"
private const val MESSAGE_TYPE = "type"
private const val USER_ID = "userId"
private const val APP_ID = "appId"

/**
 * Binder of the step `rabbitmq.consume`, which consumes the messages of a queue and forwards each of them to the next
 * step, see [consume].
 *
 * ```yaml
 * - rabbitmq.consume:
 *     connection: { host: localhost, port: 5672, username: user, password: "{{ secret('rabbitmq.password') }}" }
 *     queue: orders
 *     concurrency: 2
 *     deserialize: json
 * - verify: input.value.quantity > 0
 * ```
 *
 * The output is a record with the deserialized message under `value`, and `exchangeName`, `routingKey`, `offset`,
 * `consumedTimestamp` and `properties`.
 */
@PluginComponent
internal class ConsumeBinder : StepBinder {

    override val type = "rabbitmq.consume"

    override val placement = Placement.ROOT

    override val properties = properties {
        connectionProperty()
        value(QUEUE, String::class, "Name of the queue to consume", required = true)
        value(PREFETCH_COUNT, Int::class, "Number of messages sent by the broker before an acknowledgement, defaults to 10")
        value(CONCURRENCY, Int::class, "Number of channels consuming the queue concurrently, defaults to 1")
        value(DESERIALIZE, String::class, "Deserializer of the messages: string, bytes, json or jsonNode, defaults to string")
        monitoring()
    }

    @Suppress("UNCHECKED_CAST")
    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val deserializer = node[DESERIALIZE]?.let { context.alias(DESERIALIZER, it) as MessageDeserializer<Any> }
        val step = (anchor as StepAnchor.Root).scenario.rabbitmq().consume {
            node[CONNECTION]?.let { connection -> connection { context.bindConnection(this, connection.asObject()) } }
            queue(context.value(node.required(QUEUE)))
            context.atLeast(node, PREFETCH_COUNT, 0)?.let { prefetchCount(it) }
            context.atLeast(node, CONCURRENCY, 1)?.let { concurrency(it) }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
        return deserializer?.let { step.deserialize(it) } ?: step
    }
}

/**
 * Binder of the step `rabbitmq.produce`, which publishes messages to exchanges of RabbitMQ and forwards the input
 * with the published records to the next step, see [produce].
 *
 * The messages are written as a literal list of records, or once for each item of a list returned by `forEach`.
 * Their fields are templates evaluated for each execution, with the variables `input` and `context`:
 *
 * ```yaml
 * - rabbitmq.produce:
 *     connection: { host: localhost, port: 5672 }
 *     forEach: input.orders
 *     as: order
 *     record:
 *       exchange: orders
 *       routingKey: "{{ order.country }}"
 *       value: "{{ order }}"
 *       properties: { contentType: application/json, headers: { minion: "{{ context.minionId }}" } }
 * - verify: input.records.size() == input.input.orders.size()
 * ```
 *
 * A `value` that is a text is sent in UTF-8, bytes unchanged, and any other value as JSON. The output has the
 * received value under `input` and the published [RabbitMqProducerRecord]s under `records`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@PluginComponent
internal class ProduceBinder : StepBinder {

    override val type = "rabbitmq.produce"

    override val placement = Placement.NEXT

    override val properties = properties {
        connectionProperty()
        records(PRODUCER_RECORD, "Messages to publish")
        value(CONCURRENCY, Int::class, "Number of channels publishing the messages concurrently, defaults to 1")
        monitoring()
    }

    @Suppress("UNCHECKED_CAST")
    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val records = context.records(node, PRODUCER_RECORD, VARIABLES)!!
        return ((anchor as StepAnchor.Next).previous as StepSpecification<*, Any?, *>).rabbitmq().produce {
            node[CONNECTION]?.let { connection -> connection { context.bindConnection(this, connection.asObject()) } }
            records { stepContext, input -> records.evaluate(stepContext.scope(input)).map(::producerRecord) }
            context.atLeast(node, CONCURRENCY, 1)?.let { concurrency(it) }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }

    private fun producerRecord(fields: Map<String, Any?>) = RabbitMqProducerRecord(
        exchange = fields[EXCHANGE].toString(),
        routingKey = fields[ROUTING_KEY]?.toString().orEmpty(),
        props = (fields[PROPERTIES] as Map<*, *>?)?.let(::basicProperties),
        value = bytes(fields[VALUE])
    )

    private fun basicProperties(fields: Map<*, *>): AMQP.BasicProperties = AMQP.BasicProperties.Builder()
        .contentType(fields[CONTENT_TYPE]?.toString())
        .contentEncoding(fields[CONTENT_ENCODING]?.toString())
        .headers((fields[HEADERS] as Map<*, *>?)?.entries?.associate { (name, value) -> name.toString() to value })
        .deliveryMode((fields[DELIVERY_MODE] as Number?)?.toInt())
        .priority((fields[PRIORITY] as Number?)?.toInt())
        .correlationId(fields[CORRELATION_ID]?.toString())
        .replyTo(fields[REPLY_TO]?.toString())
        .expiration(fields[EXPIRATION]?.toString())
        .messageId(fields[MESSAGE_ID]?.toString())
        .type(fields[MESSAGE_TYPE]?.toString())
        .userId(fields[USER_ID]?.toString())
        .appId(fields[APP_ID]?.toString())
        .build()

    private fun bytes(value: Any?): ByteArray = when (value) {
        null -> ByteArray(0)
        is ByteArray -> value
        is String -> value.toByteArray(Charsets.UTF_8)
        else -> JSON.writeValueAsBytes(value)
    }

    private companion object {

        val JSON = ObjectMapper()

        /**
         * Variables that the templates of the records can use.
         */
        val VARIABLES = setOf(EvaluationScope.INPUT, EvaluationScope.CONTEXT)

        val PRODUCER_RECORD = RecordsDeclaration {
            template(EXCHANGE, "Name of the exchange to publish the message to", required = true)
            template(ROUTING_KEY, "Routing key of the message, defaults to an empty key")
            template(VALUE, "Content of the message: a text sent in UTF-8, bytes, or any other value sent as JSON", required = true)
            obj(PROPERTIES, "AMQP properties of the message, defaults to none") {
                template(CONTENT_TYPE, "MIME type of the content")
                template(CONTENT_ENCODING, "Encoding of the content")
                template(HEADERS, "Headers of the message, as an object")
                template(DELIVERY_MODE, "Delivery mode: 1 for non-persistent, 2 for persistent")
                template(PRIORITY, "Priority of the message, from 0 to 9")
                template(CORRELATION_ID, "Identifier correlating the message with a request")
                template(REPLY_TO, "Name of the queue to reply to")
                template(EXPIRATION, "Expiration of the message, in milliseconds")
                template(MESSAGE_ID, "Identifier of the message")
                template(MESSAGE_TYPE, "Type of the message")
                template(USER_ID, "Identifier of the user publishing the message")
                template(APP_ID, "Identifier of the application publishing the message")
            }
        }

        fun StepContext<*, *>.scope(input: Any?) =
            EvaluationScope(input, mapOf(EvaluationScope.CONTEXT to StepContextView(this)))
    }
}

/**
 * Binder of the defaults of the RabbitMQ steps of a scenario, see [defaults].
 *
 * ```yaml
 * scenario:
 *   name: my-scenario
 *   defaults:
 *     rabbitmq:
 *       connection: { host: rabbitmq.local, port: 5672 }
 *       monitoring: { events: true }
 * ```
 */
@PluginComponent
internal class RabbitMqDefaultsBinder : ScenarioDefaultsBinder {

    override val namespace = "rabbitmq"

    override val properties = properties {
        connectionProperty()
        monitoring()
    }

    override fun bind(scenario: ConfigurableScenarioSpecification, node: ObjectNode, context: BindingContext) {
        scenario.rabbitmq().defaults {
            node[CONNECTION]?.let { connection -> connection { context.bindConnection(this, connection.asObject()) } }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }
}

/**
 * Deserializers of the messages consumed from RabbitMQ.
 */
internal val DESERIALIZER = AliasCategory("RabbitMQ deserializer", MessageDeserializer::class)

/**
 * Aliases of the [DESERIALIZER]s: `string` (UTF-8), `bytes` (unchanged), `json` (maps, lists and values)
 * and `jsonNode` (Jackson tree).
 */
@PluginComponent
internal class RabbitMqDeserializerAliasProvider : AliasProvider<MessageDeserializer<*>> {

    override val category = DESERIALIZER

    override val aliases = mapOf<String, MessageDeserializer<*>>(
        "string" to MessageStringDeserializer(),
        "bytes" to BytesDeserializer,
        "json" to MessageJsonDeserializer(Any::class),
        "jsonNode" to MessageJsonDeserializer(JsonNode::class)
    )

    private object BytesDeserializer : MessageDeserializer<ByteArray> {

        override fun deserialize(body: ByteArray) = body
    }
}

private fun PropertiesBuilder.connectionProperty() = obj(CONNECTION, "Connection to the RabbitMQ broker") {
    value(HOST, String::class, "Host name or IP address of the broker, defaults to localhost")
    value(PORT, Int::class, "Port of the broker, defaults to 5672")
    value(USERNAME, String::class, "Name of the user, defaults to guest")
    value(PASSWORD, String::class, "Password of the user, defaults to guest")
    value(VIRTUAL_HOST, String::class, "Virtual host, defaults to /")
    map(CLIENT_PROPERTIES, "Client properties sent to the broker, as texts, defaults to none")
}

/**
 * Sets the options of the connection that are present in [node], keeping the others unchanged: they may come from
 * the defaults of the scenario.
 */
private fun BindingContext.bindConnection(configuration: RabbitMqConnectionConfiguration, node: ObjectNode) {
    value<String>(node, HOST)?.let { configuration.host = it }
    atLeast(node, PORT, 1)?.let { configuration.port = it }
    value<String>(node, USERNAME)?.let { configuration.username = it }
    value<String>(node, PASSWORD)?.let { configuration.password = it }
    value<String>(node, VIRTUAL_HOST)?.let { configuration.virtualHost = it }
    node[CLIENT_PROPERTIES]?.asObject()?.let { properties ->
        configuration.clientProperties = properties.fields.mapValues { (_, property) -> value<String>(property) }
    }
}
