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
import io.qalipsis.api.scenario.ConfigurableScenarioSpecification
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder.Companion.MONITORING
import io.qalipsis.api.scenario.descriptor.ScenarioDefaultsBinder
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.plugins.redis.lettuce.configuration.defaults
import io.qalipsis.plugins.redis.lettuce.redisLettuce

/**
 * Binder of the defaults `scenario.defaults.redisLettuce`, which configures the connection and the monitoring of all
 * the Redis-Lettuce steps of the scenario, see [defaults].
 *
 * ```yaml
 * scenario:
 *   name: my-scenario
 *   defaults:
 *     redisLettuce:
 *       connection: { nodes: [ "localhost:6379" ], authPassword: "{{ secret('redis-password') }}" }
 *       monitoring: { events: true }
 * ```
 */
@PluginComponent
internal class RedisLettuceDefaultsBinder : ScenarioDefaultsBinder {

    override val namespace = NAMESPACE

    override val properties = properties {
        connectionProperty()
        monitoring()
    }

    override fun bind(scenario: ConfigurableScenarioSpecification, node: ObjectNode, context: BindingContext) {
        scenario.redisLettuce().defaults {
            node[CONNECTION]?.let { connectionNode -> connection { context.bindConnection(this, connectionNode.asObject()) } }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }
}
