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


package io.qalipsis.plugins.redis.lettuce.descriptor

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
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.plugins.redis.lettuce.redisLettuce
import io.qalipsis.plugins.redis.lettuce.streams.producer.LettuceStreamsProduceRecord
import io.qalipsis.plugins.redis.lettuce.streams.producer.streamsProduce

private const val KEY = "key"
private const val VALUE = "value"

/**
 * Binder of the step `redisLettuce.streamsProduce`, which adds entries to Redis streams, see [streamsProduce].
 *
 * ```yaml
 * - redisLettuce.streamsProduce:
 *     connection: { nodes: [ "localhost:6379" ] }
 *     records:
 *       - { key: orders, value: { id: "{{ input.id }}", status: PAID } }
 * # or one entry for each item of a list
 * - redisLettuce.streamsProduce:
 *     forEach: input.orders
 *     as: order
 *     record: { key: orders, value: "{{ order }}" }
 * ```
 *
 * The output is a `LettuceStreamsProducerResult` with the `input`, the `sendingFailures` and the `meters` of the execution.
 */
@PluginComponent
internal class StreamsProduceBinder : StepBinder {

    override val type = "$NAMESPACE.streamsProduce"

    override val placement = Placement.NEXT

    override val properties = properties {
        connectionProperty()
        records(STREAM_RECORD, "Entries to add to the streams")
        monitoring()
    }

    @Suppress("UNCHECKED_CAST")
    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val records = context.records(node, STREAM_RECORD, VARIABLES)!!
        return ((anchor as StepAnchor.Next).previous as StepSpecification<*, Any?, *>).redisLettuce().streamsProduce {
            node[CONNECTION]?.let { connectionNode -> connection { context.bindConnection(this, connectionNode.asObject()) } }
            records { stepContext, input ->
                records.evaluate(stepContext.scope(input)).map { fields ->
                    LettuceStreamsProduceRecord(textOf(KEY, fields[KEY]), textsOf(VALUE, fields[VALUE]))
                }
            }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }

    private companion object {

        val STREAM_RECORD = RecordsDeclaration {
            template(KEY, "Key of the stream", required = true)
            template(VALUE, "Map of the fields of the entry", required = true)
        }
    }
}
