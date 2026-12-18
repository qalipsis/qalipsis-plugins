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
import io.qalipsis.api.scenario.descriptor.StepAnchor
import io.qalipsis.api.scenario.descriptor.StepBinder
import io.qalipsis.api.scenario.descriptor.atLeast
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.plugins.kafka.consumer.KafkaConsumerConfigurableSpecification
import io.qalipsis.plugins.kafka.consumer.consume
import io.qalipsis.plugins.kafka.kafka
import org.apache.kafka.clients.consumer.OffsetResetStrategy
import org.apache.kafka.common.serialization.Deserializer
import org.apache.kafka.common.serialization.Serdes
import java.time.Duration
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/**
 * Binder of the step `kafka.consume`, which polls the records of topics and forwards them as batches, or one by one
 * with `flatten`, see [consume].
 *
 * ```yaml
 * - kafka.consume:
 *     bootstrap: "{{ config('kafka.bootstrap') }}"
 *     topics: [ orders ]
 *     groupId: my-group
 *     offsetReset: EARLIEST
 *     keyDeserializer: string
 *     valueDeserializer: json
 *     flatten: true
 * - verify: input.record.value.quantity > 0
 * ```
 *
 * The output is a batch with the consumed `records` and the `meters`, or with `flatten` one result for each record,
 * with the consumed `record` (`key`, `value`, `topic`, `partition`, `offset`, `headers`...) and the `meters`.
 */
@PluginComponent
internal class KafkaConsumeBinder : StepBinder {

    override val type = "kafka.consume"

    override val placement = Placement.ROOT

    override val properties = properties {
        clientProperties()
        values(TOPICS, String::class, "Topics to consume, exclusive with $TOPICS_PATTERN")
        value(TOPICS_PATTERN, String::class, "Regular expression of the topics to consume, exclusive with $TOPICS")
        value(GROUP_ID, String::class, "Consumer group", required = true)
        value(OFFSET_RESET, OffsetResetStrategy::class, "Where to start when the group has no offset, defaults to LATEST")
        value(POLL_TIMEOUT, Duration::class, "Maximal duration to wait for records at each poll, defaults to 1 second")
        value(MAX_POLLED_RECORDS, Int::class, "Maximal number of records returned by a poll, defaults to 500")
        value(CONCURRENCY, Int::class, "Number of concurrent consumers in the group, defaults to 1")
        value(KEY_DESERIALIZER, String::class, DESERIALIZER_DESCRIPTION.format("keys"))
        value(VALUE_DESERIALIZER, String::class, DESERIALIZER_DESCRIPTION.format("values"))
        value(FLATTEN, Boolean::class, "Forwards each record apart instead of the whole batch, defaults to false")
        monitoring()
    }

    @Suppress("UNCHECKED_CAST")
    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val keyDeserializer = deserializerOf(node, KEY_DESERIALIZER, context) as Deserializer<Any>
        val valueDeserializer = deserializerOf(node, VALUE_DESERIALIZER, context) as Deserializer<Any>
        val consumer = (anchor as StepAnchor.Root).scenario.kafka().consume { context.bindConsumer(this, node) }
        return if (context.value<Boolean>(node, FLATTEN) == true) {
            consumer.flatten(keyDeserializer, valueDeserializer)
        } else {
            consumer.deserialize(keyDeserializer, valueDeserializer)
        }
    }

    private fun deserializerOf(node: ObjectNode, name: String, context: BindingContext): Deserializer<*> =
        node[name]?.let(context::deserializer) ?: Serdes.ByteArray().deserializer()

    private fun BindingContext.bindConsumer(consumer: KafkaConsumerConfigurableSpecification<*, *>, node: ObjectNode) {
        value<String>(node, BOOTSTRAP)?.let { consumer.bootstrap(it) }
        bindTopics(consumer, node)
        consumer.groupId(value<String>(node.required(GROUP_ID)))
        value<OffsetResetStrategy>(node, OFFSET_RESET)?.let { consumer.offsetReset(it) }
        value<Duration>(node, POLL_TIMEOUT)?.let {
            if (it.isNegative) throw node.required(POLL_TIMEOUT).error("The duration '$POLL_TIMEOUT' should not be negative")
            consumer.pollTimeout(it)
        }
        atLeast(node, MAX_POLLED_RECORDS, 1)?.let { consumer.maxPolledRecords(it) }
        atLeast(node, CONCURRENCY, 1)?.let { consumer.concurrency(it) }
        clientProperties(node)?.let { consumer.properties(it) }
        node[MONITORING]?.let { monitoring -> consumer.monitoring { bindMonitoring(this, monitoring) } }
    }

    /**
     * Applies either the list of topics or their pattern, exactly one of them being expected.
     */
    private fun BindingContext.bindTopics(consumer: KafkaConsumerConfigurableSpecification<*, *>, node: ObjectNode) {
        val topics = node[TOPICS]?.asList()?.items?.map { value<String>(it) }
        val pattern = node[TOPICS_PATTERN]
        when {
            (topics == null) == (pattern == null) -> throw node.error("Exactly one of $TOPICS, $TOPICS_PATTERN is expected")
            topics != null -> {
                if (topics.isEmpty()) throw node.required(TOPICS).error("At least one topic is expected")
                consumer.topics(*topics.toTypedArray())
            }
            else -> {
                val regex = value<String>(pattern!!)
                val compiled = try {
                    Pattern.compile(regex)
                } catch (e: PatternSyntaxException) {
                    throw pattern.error("The pattern '$regex' is not a valid regular expression", e)
                }
                consumer.topicsPattern(compiled)
            }
        }
    }

    private companion object {
        const val TOPICS = "topics"
        const val TOPICS_PATTERN = "topicsPattern"
        const val GROUP_ID = "groupId"
        const val OFFSET_RESET = "offsetReset"
        const val POLL_TIMEOUT = "pollTimeout"
        const val MAX_POLLED_RECORDS = "maxPolledRecords"
        const val CONCURRENCY = "concurrency"
        const val KEY_DESERIALIZER = "keyDeserializer"
        const val VALUE_DESERIALIZER = "valueDeserializer"
        const val FLATTEN = "flatten"
        const val DESERIALIZER_DESCRIPTION = "Deserializer of the %s: string, bytes, int, long, short, float, double, " +
                "uuid, json or the qualified name of a class implementing org.apache.kafka.common.serialization.Deserializer, " +
                "defaults to bytes"
    }
}
