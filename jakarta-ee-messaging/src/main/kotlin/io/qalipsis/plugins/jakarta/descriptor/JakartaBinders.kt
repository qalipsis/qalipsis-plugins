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

import com.fasterxml.jackson.databind.ObjectMapper
import io.qalipsis.api.annotations.PluginComponent
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.scenario.ConfigurableScenarioSpecification
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.DescriptorNode
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.Placement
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
import io.qalipsis.plugins.jakarta.JakartaDeserializer
import io.qalipsis.plugins.jakarta.configuration.defaults
import io.qalipsis.plugins.jakarta.consumer.consume
import io.qalipsis.plugins.jakarta.destination.Queue
import io.qalipsis.plugins.jakarta.destination.Topic
import io.qalipsis.plugins.jakarta.jakarta
import io.qalipsis.plugins.jakarta.producer.JakartaMessageType
import io.qalipsis.plugins.jakarta.producer.JakartaProducerRecord
import io.qalipsis.plugins.jakarta.producer.produce
import kotlinx.coroutines.ExperimentalCoroutinesApi
import java.io.Serializable

private const val QUEUES = "queues"
private const val TOPICS = "topics"
private const val DESERIALIZE = "deserialize"
private const val PRODUCERS = "producers"
private const val QUEUE = "queue"
private const val TOPIC = "topic"
private const val MESSAGE_TYPE = "type"
private val MESSAGE_TYPES = listOf(JakartaMessageType.TEXT, JakartaMessageType.BYTES, JakartaMessageType.OBJECT)
private const val VALUE = "value"
private const val MISSING_CONNECTION = "The property '$CONNECTION' is missing, in the step and in the defaults of the scenario"

/**
 * Binder of the step `jakarta.consume`, which consumes the messages of queues or topics and forwards each of them to
 * the next step, see [consume].
 *
 * ```yaml
 * - jakarta.consume:
 *     connection:
 *       provider: artemis
 *       url: tcp://localhost:61616
 *       username: user
 *       password: "{{ secret('jakarta.password') }}"
 *     queues: [ orders ]
 *     session: { acknowledgeMode: DUPS_OK_ACKNOWLEDGE }
 *     deserialize: json
 * - verify: input.record.value.quantity > 0
 * ```
 *
 * The output has the consumed `record` (`value`, `destination`, `messageId`, `correlationId`, `priority`,
 * `timestamp`...) and the `meters`.
 */
@PluginComponent
internal class JakartaConsumeBinder : StepBinder {

    override val type = "jakarta.consume"

    override val placement = Placement.ROOT

    override val properties = properties {
        connectionProperty()
        values(QUEUES, String::class, "Queues to consume, exclusive with $TOPICS")
        values(TOPICS, String::class, "Topics to consume, exclusive with $QUEUES")
        sessionProperty()
        value(
            DESERIALIZE, String::class,
            "Deserializer of the messages: string, bytes, json, jsonNode or the qualified name of a class implementing " +
                    "${JakartaDeserializer::class.qualifiedName}, defaults to string"
        )
        monitoring()
    }

    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val scenario = (anchor as StepAnchor.Root).scenario
        val connection = node[CONNECTION]?.asObject()?.let { connectionNode ->
            connectionNode[CLIENT_ID]?.let {
                throw connectionNode.errorOn(CLIENT_ID, "The client identifier of the consumers is set by the step")
            }
            context.bindConnection(connectionNode)
        } ?: defaultConnection(scenario) ?: throw node.error(MISSING_CONNECTION)
        val (destinationsName, destinations) = destinations(node, context)
        if (destinationsName == TOPICS && !connection.provider.supportsTopics) {
            throw node.errorOn(TOPICS, "The provider '${connection.provider.name}' does not support topics")
        }
        val step = scenario.jakarta().consume {
            if (destinationsName == QUEUES) {
                queues(*destinations.toTypedArray())
                queueConnection { connection.queueConnection() }
            } else {
                topics(*destinations.toTypedArray())
                topicConnection { connection.topicConnection() }
            }
            node[SESSION]?.let { session(context.sessionFactory(it.asObject())) }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
        return node[DESERIALIZE]?.let { step.deserialize(context.deserializer(it)) } ?: step
    }

    /**
     * Returns the kind of the destinations and their names, exactly one kind being expected.
     */
    private fun destinations(node: ObjectNode, context: BindingContext): Pair<String, List<String>> {
        val declared = listOf(QUEUES, TOPICS).filter { it in node.fields }
        if (declared.size != 1) throw node.error("Exactly one of $QUEUES, $TOPICS is expected")
        val name = declared.single()
        val destinations = node.required(name).asList().items.map { context.value<String>(it) }
        if (destinations.isEmpty()) throw node.required(name).error("At least one destination is expected")
        return name to destinations
    }

    /**
     * Returns the deserializer of an alias, or creates the one of a qualified class name.
     */
    @Suppress("UNCHECKED_CAST")
    private fun BindingContext.deserializer(node: DescriptorNode): JakartaDeserializer<Any> {
        val name = value<String>(node)
        return if ('.' in name) {
            try {
                Class.forName(name).getDeclaredConstructor().newInstance() as JakartaDeserializer<Any>
            } catch (e: Exception) {
                throw node.error("The deserializer '$name' cannot be created: ${e.message}", e)
            }
        } else {
            alias(DESERIALIZER, node) as JakartaDeserializer<Any>
        }
    }
}

/**
 * Binder of the step `jakarta.produce`, which sends messages to queues or topics and forwards the input with the
 * meters of the sending to the next step, see [produce].
 *
 * The messages are written as a literal list of records, or once for each item of a list returned by `forEach`.
 * Their fields are templates evaluated for each execution, with the variables `input` and `context`:
 *
 * ```yaml
 * - jakarta.produce:
 *     connection: { provider: amqp, url: "amqp://localhost:5672" }
 *     forEach: input.orders
 *     as: order
 *     record:
 *       queue: orders
 *       value: "{{ order }}"
 * - verify: input.metrics.producedRecords == size(input.input.orders)
 * ```
 *
 * Without `type`, a text is sent as a TEXT message, bytes as a BYTES message and any other value as a TEXT message
 * containing JSON. The output has the received value under `input` and the meters of the sending under `metrics`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@PluginComponent
internal class JakartaProduceBinder : StepBinder {

    override val type = "jakarta.produce"

    override val placement = Placement.NEXT

    override val properties = properties {
        connectionProperty()
        sessionProperty()
        records(PRODUCER_RECORD, "Messages to send")
        value(PRODUCERS, Int::class, "Number of threads sending the messages, defaults to 1")
        monitoring()
    }

    @Suppress("UNCHECKED_CAST")
    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val previous = (anchor as StepAnchor.Next).previous as StepSpecification<*, Any?, *>
        val connection = node[CONNECTION]?.let { context.bindConnection(it.asObject()) }
            ?: defaultConnection(previous.scenario) ?: throw node.error(MISSING_CONNECTION)
        verifyDestinations(node, connection)
        val records = context.records(node, PRODUCER_RECORD, VARIABLES)!!
        return previous.jakarta().produce {
            connect { connection.connection() }
            node[SESSION]?.let { session(context.sessionFactory(it.asObject())) }
            records { stepContext, input -> records.evaluate(stepContext.scope(input)).map(::producerRecord) }
            context.atLeast(node, PRODUCERS, 1)?.let { producers(it) }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }

    /**
     * Verifies that each written record has exactly one destination, supported by the provider.
     */
    private fun verifyDestinations(node: ObjectNode, connection: DeclaredConnection) {
        val records = node[RecordsDeclaration.RECORDS]?.asList()?.items.orEmpty() + listOfNotNull(node[RecordsDeclaration.RECORD])
        records.filterIsInstance<ObjectNode>().forEach { record ->
            val destinations = listOf(QUEUE, TOPIC).filter { it in record.fields }
            if (destinations.size != 1) throw record.error("Exactly one of $QUEUE, $TOPIC is expected")
            if (TOPIC in destinations && !connection.provider.supportsTopics) {
                throw record.errorOn(TOPIC, "The provider '${connection.provider.name}' does not support topics")
            }
        }
    }

    private fun messageType(name: String) = MESSAGE_TYPES.firstOrNull { it.name.equals(name, ignoreCase = true) }
        ?: throw IllegalArgumentException("The message type '$name' is unknown, expected: TEXT, BYTES or OBJECT")

    private fun producerRecord(fields: Map<String, Any?>): JakartaProducerRecord {
        val destination = fields[QUEUE]?.let { Queue(it.toString()) } ?: Topic(fields[TOPIC].toString())
        val type = fields[MESSAGE_TYPE]?.let { messageType(it.toString()) }
        val value = fields[VALUE]
        return when (type) {
            JakartaMessageType.TEXT -> JakartaProducerRecord(destination, type, text(value))
            JakartaMessageType.BYTES -> JakartaProducerRecord(destination, type, bytes(value))
            JakartaMessageType.OBJECT -> JakartaProducerRecord(destination, type, serializable(value))
            else -> when (value) {
                is ByteArray -> JakartaProducerRecord(destination, JakartaMessageType.BYTES, value)
                else -> JakartaProducerRecord(destination, JakartaMessageType.TEXT, text(value))
            }
        }
    }

    private fun text(value: Any?): String = value as? String ?: JSON.writeValueAsString(value)

    private fun bytes(value: Any?): ByteArray = when (value) {
        is ByteArray -> value
        is String -> value.toByteArray(Charsets.UTF_8)
        else -> JSON.writeValueAsBytes(value)
    }

    /**
     * Converts the maps and lists of the evaluated templates into serializable collections.
     */
    private fun serializable(value: Any?): Serializable = when (value) {
        is Map<*, *> -> LinkedHashMap(value.mapValues { (_, item) -> serializable(item) })
        is List<*> -> ArrayList(value.map(::serializable))
        is Serializable -> value
        else -> throw IllegalArgumentException("The value of type ${value?.let { it::class.qualifiedName }} is not serializable")
    }

    private companion object {

        val JSON = ObjectMapper()

        /**
         * Variables that the templates of the records can use.
         */
        val VARIABLES = setOf(EvaluationScope.INPUT, EvaluationScope.CONTEXT)

        val PRODUCER_RECORD = RecordsDeclaration {
            template(QUEUE, "Name of the queue to send the message to, exclusive with $TOPIC")
            template(TOPIC, "Name of the topic to send the message to, exclusive with $QUEUE")
            template(MESSAGE_TYPE, "Type of the message: TEXT, BYTES or OBJECT, defaults to TEXT, or BYTES for bytes")
            template(
                VALUE, "Content of the message: a text, bytes, or any other value sent as JSON in a TEXT or BYTES message",
                required = true
            )
        }

        fun StepContext<*, *>.scope(input: Any?) =
            EvaluationScope(input, mapOf(EvaluationScope.CONTEXT to StepContextView(this)))
    }
}

/**
 * Binder of the defaults of the Jakarta steps of a scenario, see [defaults]. The consumers use the connection for
 * their queues or topics, the producers for their messages, with the client identifier when it is set.
 *
 * ```yaml
 * scenario:
 *   name: my-scenario
 *   defaults:
 *     jakarta:
 *       connection: { provider: artemis, url: "tcp://broker:61616" }
 *       session: { acknowledgeMode: DUPS_OK_ACKNOWLEDGE }
 *       monitoring: { events: true }
 * ```
 */
@PluginComponent
internal class JakartaDefaultsBinder : ScenarioDefaultsBinder {

    override val namespace = "jakarta"

    override val properties = properties {
        connectionProperty()
        sessionProperty()
        monitoring()
    }

    override fun bind(scenario: ConfigurableScenarioSpecification, node: ObjectNode, context: BindingContext) {
        val connection = node[CONNECTION]?.let { context.bindConnection(it.asObject()) }
        connection?.let { registerDefaultConnection(scenario, it) }
        scenario.jakarta().defaults {
            connection?.let {
                connection { it.connection() }
                queueConnection { it.queueConnection() }
            }
            node[SESSION]?.let { session(context.sessionFactory(it.asObject())) }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }
}
