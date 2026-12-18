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
import io.qalipsis.api.scenario.descriptor.positiveDuration
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.plugins.redis.lettuce.RedisLettuceScenarioSpecification
import io.qalipsis.plugins.redis.lettuce.poll.LettucePollStepSpecification
import io.qalipsis.plugins.redis.lettuce.poll.pollHscan
import io.qalipsis.plugins.redis.lettuce.poll.pollScan
import io.qalipsis.plugins.redis.lettuce.poll.pollSscan
import io.qalipsis.plugins.redis.lettuce.poll.pollZscan
import io.qalipsis.plugins.redis.lettuce.redisLettuce
import java.time.Duration

private const val KEY_OR_PATTERN = "keyOrPattern"
private const val POLL_DELAY = "pollDelay"

/**
 * Creates a poll step with the configuration of the declarative scenario.
 */
private typealias PollCreation =
        RedisLettuceScenarioSpecification.(LettucePollStepSpecification<Any>.() -> Unit) -> LettucePollStepSpecification<*>

/**
 * Common binder of the steps polling Redis with a SCAN command, which only differ by the command.
 *
 * The output is a `LettucePollResult` with the polled `records`, or each record individually when `flatten` is true.
 */
internal abstract class AbstractPollBinder(function: String, keyDescription: String, private val creation: PollCreation) :
    StepBinder {

    override val type = "$NAMESPACE.$function"

    override val placement = Placement.ROOT

    override val properties = properties {
        connectionProperty()
        value(KEY_OR_PATTERN, String::class, keyDescription, required = true)
        value(POLL_DELAY, Duration::class, "Delay between the end of a poll and the start of the next one, defaults to 10 seconds")
        flattenProperty()
        monitoring()
    }

    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val keyOrPattern = context.value<String>(node.required(KEY_OR_PATTERN))
        if (keyOrPattern.isBlank()) throw node.required(KEY_OR_PATTERN).error("The value of '$KEY_OR_PATTERN' should not be blank")
        val pollDelay = context.positiveDuration(node, POLL_DELAY)
        val step = (anchor as StepAnchor.Root).scenario.redisLettuce().creation {
            node[CONNECTION]?.let { connectionNode -> connection { context.bindConnection(this, connectionNode.asObject()) } }
            keyOrPattern(keyOrPattern)
            pollDelay?.let { pollDelay(it) }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
        return if (context.value<Boolean>(node, FLATTEN) == true) step.flatten() else step
    }
}

/**
 * Binder of the step `redisLettuce.pollScan`, which periodically polls the keys matching a pattern, see [pollScan].
 *
 * ```yaml
 * - redisLettuce.pollScan:
 *     connection: { nodes: [ "localhost:6379" ], authPassword: "{{ secret('redis-password') }}" }
 *     keyOrPattern: "user-*"
 *     pollDelay: 1s
 *     flatten: true
 * ```
 *
 * The value of each record is the name of a key.
 */
@Suppress("UNCHECKED_CAST")
@PluginComponent
internal class PollScanBinder : AbstractPollBinder(
    "pollScan", "Pattern of the keys to poll",
    { configuration -> pollScan(configuration as LettucePollStepSpecification<String>.() -> Unit) }
)

/**
 * Binder of the step `redisLettuce.pollSscan`, which periodically polls the members of a set, see [pollSscan].
 *
 * ```yaml
 * - redisLettuce.pollSscan: { connection: { nodes: [ "localhost:6379" ] }, keyOrPattern: users, flatten: true }
 * ```
 *
 * The value of each record is a member of the set.
 */
@Suppress("UNCHECKED_CAST")
@PluginComponent
internal class PollSscanBinder : AbstractPollBinder(
    "pollSscan", "Key of the set to poll",
    { configuration -> pollSscan(configuration as LettucePollStepSpecification<String>.() -> Unit) }
)

/**
 * Binder of the step `redisLettuce.pollHscan`, which periodically polls the fields of a hash, see [pollHscan].
 *
 * ```yaml
 * - redisLettuce.pollHscan: { connection: { nodes: [ "localhost:6379" ] }, keyOrPattern: colors, flatten: true }
 * - verify: input.value.second != ''
 * ```
 *
 * The value of each record has the name of the field as `first` and its value as `second`.
 */
@Suppress("UNCHECKED_CAST")
@PluginComponent
internal class PollHscanBinder : AbstractPollBinder(
    "pollHscan", "Key of the hash to poll",
    { configuration -> pollHscan(configuration as LettucePollStepSpecification<Pair<String, String>>.() -> Unit) }
)

/**
 * Binder of the step `redisLettuce.pollZscan`, which periodically polls the members of a sorted set, see [pollZscan].
 *
 * ```yaml
 * - redisLettuce.pollZscan: { connection: { nodes: [ "localhost:6379" ] }, keyOrPattern: scores, flatten: true }
 * - verify: input.value.first > 0.0
 * ```
 *
 * The value of each record has the score as `first` and the member as `second`.
 */
@Suppress("UNCHECKED_CAST")
@PluginComponent
internal class PollZscanBinder : AbstractPollBinder(
    "pollZscan", "Key of the sorted set to poll",
    { configuration -> pollZscan(configuration as LettucePollStepSpecification<Pair<Double, String>>.() -> Unit) }
)
