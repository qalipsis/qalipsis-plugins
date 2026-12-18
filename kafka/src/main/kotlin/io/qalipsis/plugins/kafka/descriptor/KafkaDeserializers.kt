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
import io.qalipsis.api.scenario.descriptor.AliasCategory
import io.qalipsis.api.scenario.descriptor.AliasProvider
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.DescriptorNode
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.plugins.kafka.serdes.jsonSerde
import org.apache.kafka.common.serialization.Deserializer
import org.apache.kafka.common.serialization.Serdes

/**
 * Creates a new [Deserializer] of Kafka keys or values, for each step using it.
 */
fun interface KafkaDeserializerFactory {

    fun create(): Deserializer<*>

    companion object {

        /**
         * Deserializers of Kafka that a declarative scenario refers to by alias, such as `string` or `json`.
         * Other plugins can contribute to it with their own [AliasProvider].
         */
        val CATEGORY = AliasCategory("Kafka deserializer", KafkaDeserializerFactory::class)
    }
}

/**
 * Aliases of the [Serdes] of Kafka, and `json` to read the JSON documents as maps, lists and values.
 */
@PluginComponent
internal class KafkaDeserializerAliasProvider : AliasProvider<KafkaDeserializerFactory> {

    override val category = KafkaDeserializerFactory.CATEGORY

    override val aliases = mapOf(
        BYTES to KafkaDeserializerFactory { Serdes.ByteArray().deserializer() },
        "string" to KafkaDeserializerFactory { Serdes.String().deserializer() },
        "int" to KafkaDeserializerFactory { Serdes.Integer().deserializer() },
        "long" to KafkaDeserializerFactory { Serdes.Long().deserializer() },
        "short" to KafkaDeserializerFactory { Serdes.Short().deserializer() },
        "float" to KafkaDeserializerFactory { Serdes.Float().deserializer() },
        "double" to KafkaDeserializerFactory { Serdes.Double().deserializer() },
        "uuid" to KafkaDeserializerFactory { Serdes.UUID().deserializer() },
        "json" to KafkaDeserializerFactory { jsonSerde<Any>().deserializer() }
    )

    companion object {

        const val BYTES = "bytes"
    }
}

/**
 * Creates the deserializer written in [node]: an alias of [KafkaDeserializerFactory.CATEGORY], or the fully-qualified
 * name of a class implementing [Deserializer] and having a constructor without argument.
 */
internal fun BindingContext.deserializer(node: DescriptorNode): Deserializer<*> {
    val name = value<String>(node)
    return if (QUALIFIED_NAME_SEPARATOR in name) {
        val type = runCatching { Class.forName(name) }.getOrElse { throw node.error("The class '$name' is not found", it) }
        if (!Deserializer::class.java.isAssignableFrom(type)) {
            throw node.error("The class '$name' does not implement ${Deserializer::class.java.name}")
        }
        runCatching { type.getDeclaredConstructor().newInstance() as Deserializer<*> }
            .getOrElse { throw node.error("The class '$name' cannot be created without argument", it) }
    } else {
        alias(KafkaDeserializerFactory.CATEGORY, node).create()
    }
}

private const val QUALIFIED_NAME_SEPARATOR = '.'
