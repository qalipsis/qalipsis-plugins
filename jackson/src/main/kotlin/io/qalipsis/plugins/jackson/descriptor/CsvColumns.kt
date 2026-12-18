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


package io.qalipsis.plugins.jackson.descriptor

import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.DescriptorNode
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.atLeast
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.plugins.jackson.csv.CsvColumnConfiguration
import io.qalipsis.plugins.jackson.csv.CsvHeaderConfiguration

/**
 * Columns of a CSV resource, written as a list of names or of objects:
 *
 * ```yaml
 * columns:
 *   - id                                          # nullable string
 *   - { name: price, type: double, ignoreError: true, defaultValue: 0 }
 *   - { index: 4, name: tags, type: string, trim: true, array: true, listSeparator: "," }
 * ```
 */
internal object CsvColumns {

    private const val NAME = "name"
    private const val INDEX = "index"
    private const val TYPE = "type"
    private const val TRIM = "trim"
    private const val ARRAY = "array"
    private const val LIST_SEPARATOR = "listSeparator"
    private const val IGNORE_ERROR = "ignoreError"
    private const val DEFAULT_VALUE = "defaultValue"
    private const val DEFAULT_LIST_SEPARATOR = ";"
    private const val DEFAULT_TYPE = "nullableString"

    /**
     * Functions of the DSL setting the type of a column, by their names. Only the strings can be trimmed, the other
     * types always are.
     */
    private val TYPES: Map<String, CsvColumnConfiguration<String?>.(trim: Boolean) -> CsvColumnConfiguration<*>> = mapOf(
        "nullableString" to { trim -> nullableString(trim) },
        "string" to { trim -> string(trim) },
        "nullableInteger" to { nullableInteger() },
        "integer" to { integer() },
        "nullableBigInteger" to { nullableBigInteger() },
        "bigInteger" to { bigInteger() },
        "nullableDouble" to { nullableDouble() },
        "double" to { double() },
        "nullableBigDecimal" to { nullableBigDecimal() },
        "bigDecimal" to { bigDecimal() },
        "nullableLong" to { nullableLong() },
        "long" to { long() },
        "nullableFloat" to { nullableFloat() },
        "float" to { float() },
        "nullableBoolean" to { nullableBoolean() },
        "boolean" to { boolean() }
    )

    val PROPERTIES = properties {
        value(NAME, String::class, "Name of the column, defaults to the header or to field-<index>", shorthand = true)
        value(INDEX, Int::class, "0-based position of the column, defaults to the one after the previous column")
        value(TYPE, String::class, "Type of the values: ${TYPES.keys.joinToString()}, defaults to $DEFAULT_TYPE")
        value(TRIM, Boolean::class, "Removes the leading and trailing spaces of the strings, defaults to false")
        value(ARRAY, Boolean::class, "Splits the value into a list, defaults to false")
        value(LIST_SEPARATOR, String::class, "Separator of the values of an array, defaults to $DEFAULT_LIST_SEPARATOR")
        value(IGNORE_ERROR, Boolean::class, "Replaces the values that cannot be converted by the default value, defaults to false")
        value(DEFAULT_VALUE, String::class, "Value replacing the ones that cannot be converted, defaults to null")
    }

    fun bind(header: CsvHeaderConfiguration, node: DescriptorNode, context: BindingContext) {
        PROPERTIES.itemsOf(node).forEach { column -> context.bindColumn(header, column) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun BindingContext.bindColumn(header: CsvHeaderConfiguration, node: ObjectNode) {
        val name = value<String>(node, NAME)
        val index = atLeast(node, INDEX, 0)
        val column = when {
            index == null && name == null -> throw node.error("The name or the index of the column is expected")
            index == null -> header.column(name!!)
            name == null -> header.column(index)
            else -> header.column(index, name)
        }
        val typed = (type(node) ?: TYPES.getValue(DEFAULT_TYPE)).invoke(column, value<Boolean>(node, TRIM) ?: false)
        if (value<Boolean>(node, ARRAY) == true) typed.array(value<String>(node, LIST_SEPARATOR) ?: DEFAULT_LIST_SEPARATOR)
        if (value<Boolean>(node, IGNORE_ERROR) == true) {
            val defaultValue = value<String>(node, DEFAULT_VALUE)?.let { typed.type.converter(it) }
            (typed as CsvColumnConfiguration<Any?>).ignoreError(defaultValue)
        }
    }

    private fun BindingContext.type(node: ObjectNode) = value<String>(node, TYPE)?.let { name ->
        TYPES.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value ?: throw node.required(TYPE).error("The type '$name' is unknown, expected: ${TYPES.keys.joinToString()}")
    }
}
