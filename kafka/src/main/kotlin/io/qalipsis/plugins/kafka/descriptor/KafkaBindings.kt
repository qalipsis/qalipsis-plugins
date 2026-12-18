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

import io.qalipsis.api.context.StepContext
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.DescriptorNode
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder
import io.qalipsis.api.scenario.descriptor.expression.EvaluationScope
import io.qalipsis.api.scenario.descriptor.expression.StepContextView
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

/**
 * Creates the serializer or deserializer written in [node]: the fully-qualified name of a class implementing [type]
 * and having a constructor without argument, or an alias resolved by [byAlias].
 */
internal fun <T : Any> BindingContext.serde(node: DescriptorNode, type: Class<T>, byAlias: (DescriptorNode) -> T): T {
    val name = value<String>(node)
    return if (QUALIFIED_NAME_SEPARATOR in name) {
        val implementation = runCatching { Class.forName(name) }
            .getOrElse { throw node.error("The class '$name' is not found", it) }
        if (!type.isAssignableFrom(implementation)) {
            throw node.error("The class '$name' does not implement ${type.name}")
        }
        runCatching { type.cast(implementation.getDeclaredConstructor().newInstance()) }
            .getOrElse { throw node.error("The class '$name' cannot be created without argument", it) }
    } else {
        byAlias(node)
    }
}

/**
 * Variables that the templates of the records can use.
 */
internal val VARIABLES = setOf(EvaluationScope.INPUT, EvaluationScope.CONTEXT)

/**
 * Creates the values of the variables `input` and `context` of the templates.
 */
internal fun StepContext<*, *>.scope(input: Any?) =
    EvaluationScope(input, mapOf(EvaluationScope.CONTEXT to StepContextView(this)))

private const val QUALIFIED_NAME_SEPARATOR = '.'
