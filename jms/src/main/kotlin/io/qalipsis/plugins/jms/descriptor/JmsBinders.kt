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

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import io.qalipsis.api.annotations.PluginComponent
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.scenario.ConfigurableScenarioSpecification
import io.qalipsis.api.scenario.descriptor.AliasCategory
import io.qalipsis.api.scenario.descriptor.AliasProvider
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.Placement
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder.Companion.MONITORING
import io.qalipsis.api.scenario.descriptor.RecordsDeclaration
import io.qalipsis.api.scenario.descriptor.ScalarNode
import io.qalipsis.api.scenario.descriptor.ScenarioDefaultsBinder
import io.qalipsis.api.scenario.descriptor.StepAnchor
import io.qalipsis.api.scenario.descriptor.StepBinder
import io.qalipsis.api.scenario.descriptor.expression.EvaluationScope
import io.qalipsis.api.scenario.descriptor.expression.StepContextView
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.records
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.plugins.jms.JmsDeserializer
import io.qalipsis.plugins.jms.configuration.defaults
import io.qalipsis.plugins.jms.consumer.consume
import io.qalipsis.plugins.jms.deserializer.JmsJsonDeserializer
import io.qalipsis.plugins.jms.deserializer.JmsStringDeserializer
import io.qalipsis.plugins.jms.jms
import io.qalipsis.plugins.jms.producer.JmsMessageType
import io.qalipsis.plugins.jms.producer.JmsProducerRecord
import io.qalipsis.plugins.jms.producer.produce
import kotlinx.coroutines.ExperimentalCoroutinesApi
import javax.jms.BytesMessage
import javax.jms.Message
import javax.jms.TextMessage

private const val QUEUES = "queues"
private const val TOPICS = "topics"
private const val DESERIALIZE = "deserialize"
private const val TYPE = "type"
private const val VALUE = "value"

/**
 * Message types accepted in the records, by name.
 */
private val MESSAGE_TYPES = listOf(JmsMessageType.TEXT, JmsMessageType.BYTES, JmsMessageType.OBJECT).associateBy { it.name }

/**
 * Binder of the step `jms.consume`, which consumes the messages of queues or topics and forwards each of them to the
 * next step, see [consume].
 *
 * ```yaml
 * - jms.consume:
 *     connection:
 *       provider: artemis
 *       url: tcp://localhost:61616
 *       username: user
 *       password: "{{ secret('artemis.password') }}"
 *     queues: [ orders ]
 *     deserialize: json
 * - verify: input.record.value.quantity > 0
 * ```
 *
 * The connection, required unless declared in the defaults of the scenario, is created by the client library of the
 * `provider`, which has to be in the classpath. The output has the record under `record`, with the deserialized message
 * under `value`, and `destination`, `messageId`, `correlationId`, `priority`, `timestamp`...
 */
@PluginComponent
internal class JmsConsumeBinder : StepBinder {

    override val type = "jms.consume"

    override val placement = Placement.ROOT

    override val properties = properties {
        connectionProperty()
        values(QUEUES, String::class, "Names of the queues to consume, exclusive with topics")
        values(TOPICS, String::class, "Names of the topics to consume, exclusive with queues")
        value(DESERIALIZE, String::class, "Deserializer of the messages: string, bytes, json or jsonNode, defaults to string")
        monitoring()
    }

    @Suppress("UNCHECKED_CAST")
    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val scenario = (anchor as StepAnchor.Root).scenario
        val destinationsProperty = exactlyOneOf(node, QUEUES, TOPICS)
        val destinations = node.required(destinationsProperty).asList().items.map { context.value<String>(it) }
        if (destinations.isEmpty()) {
            throw node.required(destinationsProperty).error("At least one name is expected in '$destinationsProperty'")
        }
        val connector = connector(node, context, scenario)
        if (destinationsProperty == TOPICS && !connector.provider.supportsTopics) {
            throw node.errorOn(TOPICS, "The provider '${connector.provider.name}' does not support the topics")
        }
        val deserializer = node[DESERIALIZE]?.let { context.alias(DESERIALIZER, it) as JmsDeserializer<Any> }
        val step = scenario.jms().consume {
            if (destinationsProperty == QUEUES) {
                queueConnection(connector::queueConnection)
                queues(*destinations.toTypedArray())
            } else {
                topicConnection(connector::topicConnection)
                topics(*destinations.toTypedArray())
            }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
        return deserializer?.let { step.deserialize(it) } ?: step
    }
}

/**
 * Binder of the step `jms.produce`, which produces messages to queues or topics and forwards the input with the meters
 * of the production to the next step, see [produce].
 *
 * The messages are written as a literal list of records, or once for each item of a list returned by `forEach`.
 * Their fields are templates evaluated for each execution, with the variables `input` and `context`:
 *
 * ```yaml
 * - jms.produce:
 *     connection: { provider: activemq, url: "tcp://localhost:61616" }
 *     forEach: input.orders
 *     as: order
 *     record:
 *       queue: orders
 *       type: TEXT
 *       value: "{{ order }}"
 * - verify: input.metrics.producedRecords == size(input.input.orders)
 * ```
 *
 * Each record has either a `queue` or a `topic`. Without `type`, a text is sent as a text message, bytes as a bytes
 * message and any other value as JSON in a text message. The output has the received value under `input` and the
 * meters under `metrics`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@PluginComponent
internal class JmsProduceBinder : StepBinder {

    override val type = "jms.produce"

    override val placement = Placement.NEXT

    override val properties = properties {
        connectionProperty()
        records(PRODUCER_RECORD, "Messages to produce")
        monitoring()
    }

    @Suppress("UNCHECKED_CAST")
    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val previous = (anchor as StepAnchor.Next).previous as StepSpecification<*, Any?, *>
        node[RecordsDeclaration.RECORDS]?.let { records -> PRODUCER_RECORD.item.itemsOf(records).forEach(::verifyRecord) }
        node[RecordsDeclaration.RECORD]?.let { verifyRecord(PRODUCER_RECORD.item.normalize(it)) }
        val records = context.records(node, PRODUCER_RECORD, VARIABLES)!!
        val connector = connector(node, context, previous.scenario)
        val destinations = JmsDestinations(connector)
        return previous.jms().produce {
            connect(connector::connection)
            records { stepContext, input ->
                records.evaluate(stepContext.scope(input)).map { producerRecord(it, destinations) }
            }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }

    /**
     * Verifies what is known when the scenario is loaded: a single destination and the literal message type.
     */
    private fun verifyRecord(record: ObjectNode) {
        exactlyOneOf(record, JmsDestinationType.QUEUE.property, JmsDestinationType.TOPIC.property)
        (record[TYPE] as? ScalarNode)?.let { type ->
            val name = type.value as? String
            if (name != null && !name.contains(PLACEHOLDER) && name.uppercase() !in MESSAGE_TYPES) {
                throw type.error("The message type '$name' is unknown, expected: ${MESSAGE_TYPES.keys.joinToString()}")
            }
        }
    }

    private suspend fun producerRecord(fields: Map<String, Any?>, destinations: JmsDestinations): JmsProducerRecord {
        val type = fields[TYPE]?.let { messageType(it.toString()) }
        val destination = fields[JmsDestinationType.QUEUE.property]?.let { destinations.get(JmsDestinationType.QUEUE, "$it") }
            ?: destinations.get(JmsDestinationType.TOPIC, "${fields[JmsDestinationType.TOPIC.property]}")
        val value = fields[VALUE]
        return when (type) {
            JmsMessageType.TEXT -> JmsProducerRecord(destination, JmsMessageType.TEXT, text(value))
            JmsMessageType.BYTES -> JmsProducerRecord(destination, JmsMessageType.BYTES, bytes(value))
            JmsMessageType.OBJECT -> JmsProducerRecord(destination, JmsMessageType.OBJECT, value ?: "")
            else -> when (value) {
                is ByteArray -> JmsProducerRecord(destination, JmsMessageType.BYTES, value)
                else -> JmsProducerRecord(destination, JmsMessageType.TEXT, text(value))
            }
        }
    }

    private fun messageType(name: String) = MESSAGE_TYPES[name.uppercase()]
        ?: throw IllegalArgumentException("The message type '$name' is unknown, expected: ${MESSAGE_TYPES.keys.joinToString()}")

    private fun text(value: Any?): String = when (value) {
        null -> ""
        is String -> value
        is ByteArray -> value.decodeToString()
        else -> JSON.writeValueAsString(value)
    }

    private fun bytes(value: Any?): ByteArray = when (value) {
        null -> ByteArray(0)
        is ByteArray -> value
        is String -> value.toByteArray(Charsets.UTF_8)
        else -> JSON.writeValueAsBytes(value)
    }

    private companion object {

        const val PLACEHOLDER = "{{"

        val JSON = ObjectMapper()

        /**
         * Variables that the templates of the records can use.
         */
        val VARIABLES = setOf(EvaluationScope.INPUT, EvaluationScope.CONTEXT)

        val PRODUCER_RECORD = RecordsDeclaration {
            template(JmsDestinationType.QUEUE.property, "Name of the queue to send the message to, exclusive with topic")
            template(JmsDestinationType.TOPIC.property, "Name of the topic to send the message to, exclusive with queue")
            template(
                TYPE, "Type of the message: TEXT, BYTES or OBJECT (Java serialization), defaults to BYTES for bytes and " +
                        "TEXT otherwise, any value that is not a text being sent as JSON"
            )
            template(VALUE, "Content of the message", required = true)
        }

        fun StepContext<*, *>.scope(input: Any?) =
            EvaluationScope(input, mapOf(EvaluationScope.CONTEXT to StepContextView(this)))
    }
}

/**
 * Binder of the defaults of the JMS steps of a scenario, see [defaults]. The connection is used by the steps that do
 * not declare their own one.
 *
 * ```yaml
 * scenario:
 *   name: my-scenario
 *   defaults:
 *     jms:
 *       connection: { provider: amqp, url: "amqp://broker:5672", username: user, password: "{{ secret('amqp.password') }}" }
 *       monitoring: { events: true }
 * ```
 */
@PluginComponent
internal class JmsDefaultsBinder : ScenarioDefaultsBinder {

    override val namespace = "jms"

    override val properties = properties {
        connectionProperty()
        monitoring()
    }

    override fun bind(scenario: ConfigurableScenarioSpecification, node: ObjectNode, context: BindingContext) {
        val connector = node[CONNECTION]?.let { context.bindConnection(it.asObject()) }
        connector?.let { registerDefaultConnector(scenario, it) }
        scenario.jms().defaults {
            connector?.let {
                queueConnection(it::queueConnection)
                connection(it::connection)
            }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }
}

/**
 * Deserializers of the consumed messages.
 */
internal val DESERIALIZER = AliasCategory("JMS deserializer", JmsDeserializer::class)

/**
 * Aliases of the [DESERIALIZER]s: `string` (UTF-8), `bytes` (unchanged), `json` (maps, lists and values)
 * and `jsonNode` (Jackson tree).
 */
@PluginComponent
internal class JmsDeserializerAliasProvider : AliasProvider<JmsDeserializer<*>> {

    override val category = DESERIALIZER

    override val aliases = mapOf<String, JmsDeserializer<*>>(
        "string" to JmsStringDeserializer(),
        "bytes" to BytesDeserializer,
        "json" to JmsJsonDeserializer(Any::class),
        "jsonNode" to JmsJsonDeserializer(JsonNode::class)
    )

    private object BytesDeserializer : JmsDeserializer<ByteArray> {

        override fun deserialize(message: Message): ByteArray = when (message) {
            is BytesMessage -> ByteArray(message.bodyLength.toInt()).also {
                message.reset()
                message.readBytes(it)
            }

            is TextMessage -> message.text.orEmpty().toByteArray(Charsets.UTF_8)
            else -> ByteArray(0)
        }
    }
}

/**
 * Returns the connection of the step, or the one of the defaults of the [scenario].
 */
private fun connector(node: ObjectNode, context: BindingContext, scenario: Any): JmsConnector =
    node[CONNECTION]?.let { context.bindConnection(it.asObject()) } ?: defaultConnector(scenario)
    ?: throw node.error("The property '$CONNECTION' is missing, and the scenario has no default JMS connection")

/**
 * Returns the only one of [names] that is present in [node], or fails.
 */
private fun exactlyOneOf(node: ObjectNode, vararg names: String): String {
    val present = names.filter { it in node.fields }
    return when (present.size) {
        1 -> present.single()
        0 -> throw node.error("One of the properties ${names.joinToString()} is expected")
        else -> throw node.errorOn(present[1], "Only one of the properties ${names.joinToString()} is expected")
    }
}
