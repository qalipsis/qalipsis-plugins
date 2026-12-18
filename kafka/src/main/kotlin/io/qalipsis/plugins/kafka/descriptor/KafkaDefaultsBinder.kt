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
import io.qalipsis.api.scenario.ConfigurableScenarioSpecification
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder.Companion.MONITORING
import io.qalipsis.api.scenario.descriptor.ScenarioDefaultsBinder
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.plugins.kafka.configuration.defaults
import io.qalipsis.plugins.kafka.kafka

/**
 * Binder of the defaults of all the Kafka steps of a declarative scenario, see [defaults].
 *
 * ```yaml
 * scenario:
 *   name: my-scenario
 *   defaults:
 *     kafka:
 *       bootstrap: "{{ config('kafka.bootstrap') }}"
 *       properties: { security.protocol: SASL_SSL }
 *       monitoring: { events: true }
 * ```
 */
@PluginComponent
internal class KafkaDefaultsBinder : ScenarioDefaultsBinder {

    override val namespace = "kafka"

    override val properties = properties {
        clientProperties()
        monitoring()
    }

    override fun bind(scenario: ConfigurableScenarioSpecification, node: ObjectNode, context: BindingContext) {
        scenario.kafka().defaults {
            context.value<String>(node, BOOTSTRAP)?.let { bootstrap(it) }
            context.clientProperties(node)?.let { properties(it) }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }
}
