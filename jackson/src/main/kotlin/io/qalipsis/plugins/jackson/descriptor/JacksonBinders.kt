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

import io.qalipsis.api.annotations.PluginComponent
import io.qalipsis.api.scenario.ScenarioSpecification
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.Placement
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder
import io.qalipsis.api.scenario.descriptor.StepAnchor
import io.qalipsis.api.scenario.descriptor.StepBinder
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.plugins.jackson.AbstractJacksonStepSpecification
import io.qalipsis.plugins.jackson.csv.CsvReaderStepSpecification
import io.qalipsis.plugins.jackson.csv.csvToList
import io.qalipsis.plugins.jackson.csv.csvToMap
import io.qalipsis.plugins.jackson.jackson
import io.qalipsis.plugins.jackson.json.jsonToMap
import java.nio.charset.Charset

private const val ENCODING = "encoding"
private const val LINE_SEPARATOR = "lineSeparator"
private const val COLUMN_SEPARATOR = "columnSeparator"
private const val QUOTE_CHAR = "quoteChar"
private const val ESCAPE_CHAR = "escapeChar"
private const val ALLOW_COMMENTS = "allowComments"
private const val HEADER = "header"
private const val WITH_HEADER = "withHeader"
private const val SKIP_FIRST_DATA_ROW = "skipFirstDataRow"
private const val COLUMNS = "columns"

/**
 * Binder of the step `jackson.csvToMap`, which reads a CSV resource and returns each row as a map, see [csvToMap].
 *
 * ```yaml
 * - jackson.csvToMap:
 *     classpath: users.csv
 *     columnSeparator: ";"
 *     header:
 *       withHeader: true
 *       columns: [ { name: id, type: integer }, name, { name: roles, array: true, listSeparator: "," } ]
 * - verify: input.value.id > 0
 * ```
 *
 * The output is a record with the row under `value` and its 0-based position under `ordinal`.
 */
@PluginComponent
internal class CsvToMapBinder : StepBinder {

    override val type = "jackson.csvToMap"

    override val placement = Placement.BOTH

    override val properties = CSV_PROPERTIES

    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val configuration: CsvReaderStepSpecification<Map<String, *>>.() -> Unit = { context.bindCsv(this, node) }
        return when (anchor) {
            is StepAnchor.Root -> (anchor.scenario as ScenarioSpecification).jackson().csvToMap(configuration)
            is StepAnchor.Next -> anchor.previous.jackson().csvToMap(configuration)
        }
    }
}

/**
 * Binder of the step `jackson.csvToList`, which reads a CSV resource and returns each row as a list, see [csvToList].
 *
 * ```yaml
 * - jackson.csvToList:
 *     file: /data/users.csv
 *     header: { skipFirstDataRow: true, columns: [ { index: 0, type: double } ] }
 * - verify: input.value[0] > 0.0
 * ```
 */
@PluginComponent
internal class CsvToListBinder : StepBinder {

    override val type = "jackson.csvToList"

    override val placement = Placement.BOTH

    override val properties = CSV_PROPERTIES

    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val configuration: CsvReaderStepSpecification<List<*>>.() -> Unit = { context.bindCsv(this, node) }
        return when (anchor) {
            is StepAnchor.Root -> (anchor.scenario as ScenarioSpecification).jackson().csvToList(configuration)
            is StepAnchor.Next -> anchor.previous.jackson().csvToList(configuration)
        }
    }
}

/**
 * Binder of the step `jackson.jsonToMap`, which reads a JSON array and returns each of its items as a map,
 * see [jsonToMap].
 *
 * ```yaml
 * - jackson.jsonToMap: { url: "https://example.com/users.json" }
 * - verify: input.value.name != ''
 * ```
 *
 * The configuration of the Jackson mapper, done with a function in a Kotlin scenario, is not available.
 */
@PluginComponent
internal class JsonToMapBinder : StepBinder {

    override val type = "jackson.jsonToMap"

    override val placement = Placement.BOTH

    override val properties = properties { sourceProperties() }

    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> =
        when (anchor) {
            is StepAnchor.Root -> (anchor.scenario as ScenarioSpecification).jackson().jsonToMap { context.bindSource(this, node) }
            is StepAnchor.Next -> anchor.previous.jackson().jsonToMap { context.bindSource(this, node) }
        }
}

/**
 * Locations of the resource to read, exactly one being expected.
 */
private enum class Source(val key: String, val apply: AbstractJacksonStepSpecification<*, *>.(String) -> Unit) {
    FILE("file", { file(it) }),
    CLASSPATH("classpath", { classpath(it) }),
    URL("url", { url(it) })
}

private fun PropertiesBuilder.sourceProperties() {
    value(Source.FILE.key, String::class, "Path of the file to read, absolute or relative to the working directory")
    value(Source.CLASSPATH.key, String::class, "Path of the resource of the class path to read")
    value(Source.URL.key, String::class, "URL of the resource to read")
    value(ENCODING, String::class, "Charset of the resource, defaults to UTF-8")
}

private val CSV_PROPERTIES = properties {
    sourceProperties()
    value(LINE_SEPARATOR, String::class, "Separator of the lines, defaults to the one of the system")
    value(COLUMN_SEPARATOR, String::class, "Character separating the columns, defaults to ,")
    value(QUOTE_CHAR, String::class, "Character quoting the values containing separators, defaults to \"")
    value(ESCAPE_CHAR, String::class, "Character escaping the next one, defaults to \\")
    value(ALLOW_COMMENTS, Boolean::class, "Ignores the lines starting with #, defaults to false")
    obj(HEADER, "Header and columns of the resource") {
        value(WITH_HEADER, Boolean::class, "Reads the names of the columns from the first line, defaults to false")
        value(SKIP_FIRST_DATA_ROW, Boolean::class, "Skips the first row of data, defaults to false")
        objects(COLUMNS, "Columns of the rows, by name or with options", CsvColumns.PROPERTIES)
    }
}

private fun BindingContext.bindSource(specification: AbstractJacksonStepSpecification<*, *>, node: ObjectNode) {
    val sources = Source.values().filter { it.key in node.fields }
    if (sources.size != 1) {
        throw node.error("Exactly one of ${Source.values().joinToString { it.key }} is expected")
    }
    sources.single().apply(specification, value(node.required(sources.single().key)))
    value<String>(node, ENCODING)?.let { name ->
        specification.encoding(runCatching { Charset.forName(name) }
            .getOrElse { throw node.required(ENCODING).error("The charset '$name' is not supported") })
    }
}

private fun BindingContext.bindCsv(specification: CsvReaderStepSpecification<*>, node: ObjectNode) {
    bindSource(specification, node)
    value<String>(node, LINE_SEPARATOR)?.let { specification.lineSeparator(it) }
    character(node, COLUMN_SEPARATOR)?.let { specification.columnSeparator(it) }
    character(node, QUOTE_CHAR)?.let { specification.quoteChar(it) }
    character(node, ESCAPE_CHAR)?.let { specification.escapeChar(it) }
    if (value<Boolean>(node, ALLOW_COMMENTS) == true) specification.allowComments()
    node[HEADER]?.asObject()?.let { header ->
        specification.header {
            if (value<Boolean>(header, WITH_HEADER) == true) withHeader()
            if (value<Boolean>(header, SKIP_FIRST_DATA_ROW) == true) skipFirstDataRow()
            header[COLUMNS]?.let { CsvColumns.bind(this, it, this@bindCsv) }
        }
    }
}

private fun BindingContext.character(node: ObjectNode, name: String): Char? = value<String>(node, name)?.let {
    it.singleOrNull() ?: throw node.required(name).error("The value of '$name' should be a single character")
}
