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

import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder
import io.qalipsis.api.scenario.descriptor.value

/*
 * Options shared by the steps and the defaults of the Kafka plugin in the declarative scenarios.
 */

internal const val BOOTSTRAP = "bootstrap"
internal const val PROPERTIES = "properties"

/**
 * Declares the connection to the cluster: bootstrap servers and additional properties of the client.
 */
internal fun PropertiesBuilder.clientProperties() {
    value(BOOTSTRAP, String::class, "Bootstrap servers of the cluster, separated by commas, defaults to localhost:9092")
    map(PROPERTIES, "Additional properties of the Kafka client, see https://kafka.apache.org/documentation")
}

/**
 * Reads the additional properties of the Kafka client, whose values are passed as texts that Kafka converts itself.
 */
internal fun BindingContext.clientProperties(node: ObjectNode): Map<String, Any>? =
    node[PROPERTIES]?.asObject()?.fields?.mapValues { (_, value) -> value<String>(value) }
