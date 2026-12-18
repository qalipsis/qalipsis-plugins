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

package io.qalipsis.plugins.mongodb.descriptor

import io.qalipsis.api.annotations.PluginComponent
import io.qalipsis.api.scenario.ConfigurableScenarioSpecification
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.Placement
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder.Companion.MONITORING
import io.qalipsis.api.scenario.descriptor.ScenarioDefaultsBinder
import io.qalipsis.api.scenario.descriptor.StepAnchor
import io.qalipsis.api.scenario.descriptor.StepBinder
import io.qalipsis.api.scenario.descriptor.positiveDuration
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.plugins.mongodb.configuration.defaults
import io.qalipsis.plugins.mongodb.mongodb
import io.qalipsis.plugins.mongodb.poll.poll
import org.bson.Document
import java.time.Duration

private const val TIE_BREAKER = "tieBreaker"
private const val POLL_DELAY = "pollDelay"
private const val FLATTEN = "flatten"

/**
 * Binder of the step `mongodb.poll`, which periodically searches documents and provides the new ones, see [poll].
 *
 * ```yaml
 * - mongodb.poll:
 *     connect: { connectionString: "mongodb://shop:{{ secret('mongodb') }}@localhost:27017" }
 *     database: shop
 *     collection: moves
 *     query: { action: IN }
 *     sort: { timestamp: ASC }
 *     pollDelay: 1s
 *     flatten: true
 * - verify: input.value.username != ''
 * ```
 *
 * The output is a batch of records, with `records` and `meters`, or each record apart with `flatten`: its `value` is
 * the document as a map of the fields by name.
 */
@PluginComponent
internal class MongoDbPollBinder : StepBinder {

    override val type = "$NAMESPACE.poll"

    override val placement = Placement.ROOT

    override val properties = properties {
        connectProperty()
        value(DATABASE, String::class, "Name of the database", required = true)
        value(COLLECTION, String::class, "Name of the collection", required = true)
        map(QUERY, "Query selecting the documents, written as a BSON object, such as { action: IN }, defaults to all")
        map(
            SORT, "Sorting of the documents, as the order (ASC or DESC) by field, the tie-breaker being the first field",
            required = true
        )
        value(
            TIE_BREAKER, String::class,
            "Field whose last polled value limits the documents of the next poll, defaults to the first field of `sort`"
        )
        value(POLL_DELAY, Duration::class, "Delay between the end of a poll and the start of the next one, defaults to 10s")
        value(FLATTEN, Boolean::class, "Provides the records one by one instead of a batch per poll, defaults to false")
        monitoring()
    }

    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val sorting = context.sorting(node.required(SORT).asObject())
        val firstSortField = sorting.keys.firstOrNull()
            ?: throw node.errorOn(SORT, "The property '$SORT' should contain at least one field")
        val tieBreakerField = context.value<String>(node, TIE_BREAKER) ?: firstSortField
        if (tieBreakerField != firstSortField) {
            throw node.errorOn(TIE_BREAKER, "The tie-breaker should be the first field of '$SORT'")
        }
        val step = (anchor as StepAnchor.Root).scenario.mongodb().poll {
            node[CONNECT]?.let { connect(context.clientFactory(it.asObject())) }
            search {
                database = context.value(node.required(DATABASE))
                collection = context.value(node.required(COLLECTION))
                query = node[QUERY]?.let { document(context.value<Map<*, *>>(it), QUERY) } ?: Document()
                sort = sorting
                tieBreaker = tieBreakerField
            }
            context.positiveDuration(node, POLL_DELAY)?.let { pollDelay(it) }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
        return if (context.value<Boolean>(node, FLATTEN) == true) step.flatten() else step
    }
}

/**
 * Binder of the defaults of the MongoDB steps, see [defaults].
 *
 * ```yaml
 * scenario:
 *   defaults:
 *     mongodb:
 *       connect:
 *         connectionString: "{{ config('mongodb.url') }}"
 *         username: shop
 *         password: "{{ secret('mongodb') }}"
 *       monitoring: { events: true }
 * ```
 */
@PluginComponent
internal class MongoDbDefaultsBinder : ScenarioDefaultsBinder {

    override val namespace = NAMESPACE

    override val properties = properties {
        connectProperty()
        monitoring()
    }

    override fun bind(scenario: ConfigurableScenarioSpecification, node: ObjectNode, context: BindingContext) {
        scenario.mongodb().defaults {
            node[CONNECT]?.let { connect(context.clientFactory(it.asObject())) }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }
}
