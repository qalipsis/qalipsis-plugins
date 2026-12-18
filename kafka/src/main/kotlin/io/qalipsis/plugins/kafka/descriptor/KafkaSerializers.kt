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
import io.qalipsis.plugins.kafka.serdes.jsonSerde
import org.apache.kafka.common.serialization.Serdes
import org.apache.kafka.common.serialization.Serializer
import java.util.UUID

/**
 * Creates a new [Serializer] of Kafka keys or values, for each step using it.
 */
fun interface KafkaSerializerFactory {

    fun create(): Serializer<*>

    companion object {

        /**
         * Serializers of Kafka that a declarative scenario refers to by alias, such as `string` or `json`.
         * Other plugins can contribute to it with their own [AliasProvider].
         */
        val CATEGORY = AliasCategory("Kafka serializer", KafkaSerializerFactory::class)
    }
}

/**
 * Aliases of the [Serdes] of Kafka, and `json` to write any value as a JSON document.
 *
 * The values created by the templates of a declarative scenario do not always have the type of the serializer,
 * the numbers of the expressions being for example [Long]s: they are converted before the serialization,
 * texts being parsed and other values written with their [Any.toString].
 */
@PluginComponent
internal class KafkaSerializerAliasProvider : AliasProvider<KafkaSerializerFactory> {

    override val category = KafkaSerializerFactory.CATEGORY

    override val aliases = mapOf(
        BYTES to KafkaSerializerFactory(::bytesSerializer),
        "string" to converting({ Serdes.String().serializer() }, Any::toString),
        "int" to converting({ Serdes.Integer().serializer() }) { number(it).toInt() },
        "long" to converting({ Serdes.Long().serializer() }) { number(it).toLong() },
        "short" to converting({ Serdes.Short().serializer() }) { number(it).toShort() },
        "float" to converting({ Serdes.Float().serializer() }) { number(it).toFloat() },
        "double" to converting({ Serdes.Double().serializer() }) { number(it).toDouble() },
        "uuid" to converting({ Serdes.UUID().serializer() }) { it as? UUID ?: UUID.fromString(it.toString()) },
        "json" to KafkaSerializerFactory { jsonSerde<Any>().serializer() }
    )

    private fun <T> converting(serializer: () -> Serializer<T>, conversion: (Any) -> T) =
        KafkaSerializerFactory { ConvertingSerializer(serializer(), conversion) }

    private fun number(value: Any): Number = value as? Number ?: value.toString().trim().toBigDecimal()

    companion object {

        const val BYTES = "bytes"

        /**
         * Serializer writing the bytes as they are, and the other values as texts.
         */
        fun bytesSerializer(): Serializer<Any?> =
            ConvertingSerializer(Serdes.ByteArray().serializer()) { it as? ByteArray ?: it.toString().toByteArray() }
    }
}

/**
 * Converts the values to the type of [delegate] before serializing them, `null` remaining `null`.
 */
internal class ConvertingSerializer<T>(
    private val delegate: Serializer<T>,
    private val conversion: (Any) -> T
) : Serializer<Any?> {

    override fun configure(configs: MutableMap<String, *>?, isKey: Boolean) = delegate.configure(configs, isKey)

    override fun serialize(topic: String?, data: Any?): ByteArray? = data?.let { delegate.serialize(topic, conversion(it)) }

    override fun close() = delegate.close()
}

/**
 * Creates the serializer written in [node]: an alias of [KafkaSerializerFactory.CATEGORY], or the fully-qualified
 * name of a class implementing [Serializer] and having a constructor without argument.
 */
internal fun BindingContext.serializer(node: DescriptorNode): Serializer<*> =
    serde(node, Serializer::class.java) { alias(KafkaSerializerFactory.CATEGORY, it).create() }
