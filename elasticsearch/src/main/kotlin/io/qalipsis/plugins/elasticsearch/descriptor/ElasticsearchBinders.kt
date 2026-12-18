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

package io.qalipsis.plugins.elasticsearch.descriptor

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
import io.qalipsis.plugins.elasticsearch.configuration.ElasticsearchDefaultsExtensionImpl
import io.qalipsis.plugins.elasticsearch.configuration.defaults
import io.qalipsis.plugins.elasticsearch.elasticsearch
import io.qalipsis.plugins.elasticsearch.poll.ElasticsearchPollStepSpecificationImpl
import io.qalipsis.plugins.elasticsearch.poll.poll
import java.time.Duration

private const val POLL_DELAY = "pollDelay"
private const val FLATTEN = "flatten"

/**
 * Binder of the step `elasticsearch.poll`, which periodically searches the new documents, see [poll].
 *
 * ```yaml
 * - elasticsearch.poll:
 *     client: { hosts: [ "http://localhost:9200" ], username: elastic, password: "{{ secret('es-password') }}" }
 *     index: [ building-moves ]
 *     query: { query: { term: { action: IN } }, size: 2, sort: [ timestamp, username ] }
 *     pollDelay: 1s
 *     flatten: true
 * - verify: input.value.action == 'IN'
 * ```
 *
 * The sort clauses of the query provide the tie-breaker to only fetch the new documents at each poll. The output is the
 * list of the documents of a poll, or each document apart with `flatten`; the field `value` of a document contains its
 * source, or the complete document with `fullDocument`.
 */
@PluginComponent
internal class ElasticsearchPollBinder : StepBinder {

    override val type = "$NAMESPACE.poll"

    override val placement = Placement.ROOT

    override val properties = properties {
        clientProperty()
        values(INDEX, String::class, "Indices to poll, complete or with wildcards, defaults to _all")
        template(
            QUERY, "JSON query of the first poll, as text or object known when loading the scenario, whose sort clauses " +
                    "are the tie-breaker, defaults to all the documents sorted by _id"
        )
        map(QUERY_PARAMETERS, "Query parameters of the searches, as names and texts, defaults to none")
        value(POLL_DELAY, Duration::class, "Delay between the end of a poll and the start of the next one", required = true)
        value(FLATTEN, Boolean::class, "Provides the documents one by one instead of a list per poll, defaults to false")
        documentTypeProperties()
        monitoring()
    }

    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val step = (anchor as StepAnchor.Root).scenario.elasticsearch().poll {
            node[CLIENT]?.let { client(context.restClient((this as ElasticsearchPollStepSpecificationImpl).client, it)) }
            node[INDEX]?.let { indices -> index(*indices.asList().items.map { context.value<String>(it) }.toTypedArray()) }
            node[QUERY]?.let { query -> json(context.value<Any>(query)).let { json -> query { json } } }
            node[QUERY_PARAMETERS]?.let { parameters ->
                queryParameters(*parameters.asObject().fields.map { (name, value) -> name to context.value<String>(value) }
                    .toTypedArray())
            }
            context.positiveDuration(node, POLL_DELAY)?.let { pollDelay(it) }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
        val type = context.documentType(node)
        val fullDocument = context.value<Boolean>(node, FULL_DOCUMENT) ?: false
        return when {
            context.value<Boolean>(node, FLATTEN) == true -> step.flatten(type, fullDocument)
            DESERIALIZE in node.fields || FULL_DOCUMENT in node.fields -> step.deserialize(type, fullDocument)
            else -> step
        }
    }
}

/**
 * Binder of the defaults of the Elasticsearch steps, see [defaults].
 *
 * ```yaml
 * scenario:
 *   defaults:
 *     elasticsearch:
 *       client: { hosts: [ "https://es:9200" ], apiKey: "{{ secret('es-api-key') }}" }
 *       monitoring: { events: true }
 * ```
 *
 * The settings of `client` written in a step complete the ones of the defaults.
 */
@PluginComponent
internal class ElasticsearchDefaultsBinder : ScenarioDefaultsBinder {

    override val namespace = NAMESPACE

    override val properties = properties {
        clientProperty()
        monitoring()
    }

    override fun bind(scenario: ConfigurableScenarioSpecification, node: ObjectNode, context: BindingContext) {
        scenario.elasticsearch().defaults {
            node[CLIENT]?.let { client(context.restClient((this as ElasticsearchDefaultsExtensionImpl).clientFactory, it)) }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }
}
