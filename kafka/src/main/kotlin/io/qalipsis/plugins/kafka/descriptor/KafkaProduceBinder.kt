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


package io.qalipsis.plugins.kafka.descriptor

import io.qalipsis.api.annotations.PluginComponent
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.Placement
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder.Companion.MONITORING
import io.qalipsis.api.scenario.descriptor.RecordsDeclaration
import io.qalipsis.api.scenario.descriptor.StepAnchor
import io.qalipsis.api.scenario.descriptor.StepBinder
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.records
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.plugins.kafka.kafka
import io.qalipsis.plugins.kafka.producer.KafkaProducerRecord
import io.qalipsis.plugins.kafka.producer.KafkaProducerStepSpecification
import io.qalipsis.plugins.kafka.producer.produce
import org.apache.kafka.common.serialization.Serializer

/**
 * Binder of the step `kafka.produce`, which sends records to Kafka and forwards its input, see [produce].
 *
 * The records are created for each input, either as a literal list or once for each item of a list, their fields
 * being templates:
 *
 * ```yaml
 * - kafka.produce:
 *     bootstrap: "{{ config('kafka.bootstrap') }}"
 *     clientName: producer
 *     keySerializer: string
 *     valueSerializer: json
 *     forEach: input.orders
 *     as: order
 *     record:
 *       topic: orders
 *       key: "{{ order.id }}"
 *       value: "{{ order }}"
 *       headers: { source: "{{ context.minionId }}" }
 * - verify: input.metrics.recordsCount > 0
 * ```
 *
 * The output contains the `input` of the step and the `metrics` of the sent records (`recordsCount`, `keysBytesSent`,
 * `valuesBytesSent`).
 */
@PluginComponent
internal class KafkaProduceBinder : StepBinder {

    override val type = "kafka.produce"

    override val placement = Placement.NEXT

    override val properties = properties {
        clientProperties()
        value(CLIENT_NAME, String::class, "Name of the Kafka client, defaults to an empty name")
        value(KEY_SERIALIZER, String::class, SERIALIZER_DESCRIPTION.format("keys"))
        value(VALUE_SERIALIZER, String::class, SERIALIZER_DESCRIPTION.format("values"))
        records(RECORD, "Records to send for each input")
        monitoring()
    }

    @Suppress("UNCHECKED_CAST")
    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val keySerializer = serializerOf(node, KEY_SERIALIZER, context) as Serializer<Any?>
        val valueSerializer = serializerOf(node, VALUE_SERIALIZER, context) as Serializer<Any?>
        val templates = context.records(node, RECORD, VARIABLES)!!
        return ((anchor as StepAnchor.Next).previous as StepSpecification<*, Any?, *>).kafka()
            .produce(keySerializer, valueSerializer) {
                context.bindProducer(this, node)
                records { stepContext, input -> templates.evaluate(stepContext.scope(input)).map(::toRecord) }
            }
    }

    private fun serializerOf(node: ObjectNode, name: String, context: BindingContext): Serializer<*> =
        node[name]?.let(context::serializer) ?: KafkaSerializerAliasProvider.bytesSerializer()

    private fun BindingContext.bindProducer(producer: KafkaProducerStepSpecification<*, *, *>, node: ObjectNode) {
        value<String>(node, BOOTSTRAP)?.let { producer.bootstrap(it) }
        value<String>(node, CLIENT_NAME)?.let { producer.clientName(it) }
        clientProperties(node)?.let { producer.properties(it) }
        node[MONITORING]?.let { monitoring -> producer.monitoring { bindMonitoring(this, monitoring) } }
    }

    /**
     * Converts the evaluated fields of a record into the record to send.
     */
    private fun toRecord(fields: Map<String, Any?>) = KafkaProducerRecord<Any?, Any?>(
        topic = requireNotNull(fields[TOPIC]) { "The topic of a Kafka record should not be null" }.toString(),
        partition = fields[PARTITION]?.let { (it as? Number)?.toInt() ?: it.toString().trim().toInt() },
        headers = headersOf(fields[HEADERS]),
        key = fields[KEY],
        value = fields[VALUE]
    )

    /**
     * Converts the headers into bytes, the values other than bytes being written as texts.
     */
    private fun headersOf(headers: Any?): Map<String, ByteArray> = when (headers) {
        null -> emptyMap()
        is Map<*, *> -> headers.entries.filter { it.value != null }.associate { (name, value) ->
            name.toString() to (value as? ByteArray ?: value.toString().toByteArray())
        }
        else -> throw IllegalArgumentException("The headers of a Kafka record should be a map, but were $headers")
    }

    private companion object {
        const val CLIENT_NAME = "clientName"
        const val KEY_SERIALIZER = "keySerializer"
        const val VALUE_SERIALIZER = "valueSerializer"
        const val TOPIC = "topic"
        const val PARTITION = "partition"
        const val HEADERS = "headers"
        const val KEY = "key"
        const val VALUE = "value"
        const val SERIALIZER_DESCRIPTION = "Serializer of the %s: string, bytes, int, long, short, float, double, " +
                "uuid, json or the qualified name of a class implementing org.apache.kafka.common.serialization.Serializer, " +
                "defaults to bytes, the values being converted to the type of the serializer"

        val RECORD = RecordsDeclaration {
            template(TOPIC, "Topic of the record", required = true)
            template(PARTITION, "Partition of the topic, defaults to the one chosen by the partitioner")
            template(KEY, "Key of the record, defaults to null")
            template(VALUE, "Value of the record", required = true)
            template(HEADERS, "Headers of the record, as a map of texts or bytes, defaults to none")
        }
    }
}
