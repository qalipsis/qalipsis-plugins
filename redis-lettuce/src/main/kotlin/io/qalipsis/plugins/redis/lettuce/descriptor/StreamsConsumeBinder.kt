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
import io.qalipsis.api.scenario.descriptor.StepAnchor
import io.qalipsis.api.scenario.descriptor.StepBinder
import io.qalipsis.api.scenario.descriptor.atLeast
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.plugins.redis.lettuce.redisLettuce
import io.qalipsis.plugins.redis.lettuce.streams.consumer.LettuceStreamsConsumerOffset
import io.qalipsis.plugins.redis.lettuce.streams.consumer.streamsConsume

private const val STREAM_KEY = "streamKey"
private const val GROUP = "group"
private const val OFFSET = "offset"
private const val CONCURRENCY = "concurrency"

/**
 * Binder of the step `redisLettuce.streamsConsume`, which consumes the records of a Redis stream in a consumer group,
 * see [streamsConsume].
 *
 * ```yaml
 * - redisLettuce.streamsConsume:
 *     connection: { nodes: [ "localhost:6379" ] }
 *     streamKey: orders
 *     group: qalipsis
 *     offset: LAST_CONSUMED
 *     concurrency: 5
 *     flatten: true
 * - verify: input.value['status'] == 'PAID'
 * ```
 *
 * The output is a `LettuceStreamsConsumerResult` with the consumed `records`, or each record individually when
 * `flatten` is true, whose `value` is the map of the fields of the stream entry.
 */
@PluginComponent
internal class StreamsConsumeBinder : StepBinder {

    override val type = "$NAMESPACE.streamsConsume"

    override val placement = Placement.ROOT

    override val properties = properties {
        connectionProperty()
        value(STREAM_KEY, String::class, "Key of the stream to consume", required = true)
        value(GROUP, String::class, "Name of the consumer group", required = true)
        value(
            OFFSET, LettuceStreamsConsumerOffset::class,
            "Position to start from when the group is unknown: FROM_BEGINNING, LAST_CONSUMED or LATEST, defaults to FROM_BEGINNING"
        )
        value(CONCURRENCY, Int::class, "Number of concurrent consumers, defaults to 1")
        flattenProperty()
        monitoring()
    }

    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val streamKey = context.value<String>(node.required(STREAM_KEY))
        val group = context.value<String>(node.required(GROUP))
        val offset = context.value<LettuceStreamsConsumerOffset>(node, OFFSET)
        val concurrency = context.atLeast(node, CONCURRENCY, 1)
        val step = (anchor as StepAnchor.Root).scenario.redisLettuce().streamsConsume {
            node[CONNECTION]?.let { connectionNode -> connection { context.bindConnection(this, connectionNode.asObject()) } }
            streamKey(streamKey)
            group(group)
            offset?.let { offset(it) }
            concurrency?.let { concurrency(it) }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
        return if (context.value<Boolean>(node, FLATTEN) == true) step.flatten() else step
    }
}
