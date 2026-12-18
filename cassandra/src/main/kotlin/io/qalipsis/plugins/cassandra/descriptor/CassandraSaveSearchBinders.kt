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
package io.qalipsis.plugins.cassandra.descriptor

import io.qalipsis.api.annotations.PluginComponent
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.Placement
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder.Companion.MONITORING
import io.qalipsis.api.scenario.descriptor.RecordsDeclaration
import io.qalipsis.api.scenario.descriptor.StepAnchor
import io.qalipsis.api.scenario.descriptor.StepBinder
import io.qalipsis.api.scenario.descriptor.expression.EvaluationScope
import io.qalipsis.api.scenario.descriptor.expression.Expression
import io.qalipsis.api.scenario.descriptor.expression.StepContextView
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.records
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.plugins.cassandra.cassandra
import io.qalipsis.plugins.cassandra.save.CassandraSaveRow
import io.qalipsis.plugins.cassandra.save.save
import io.qalipsis.plugins.cassandra.search.search

private const val TABLE = "table"
private const val COLUMNS = "columns"
private const val VALUES = "values"

/**
 * Variables that the templates of the saves and searches can use.
 */
private val VARIABLES = setOf(EvaluationScope.INPUT, EvaluationScope.CONTEXT)

/**
 * Format of a row to save.
 */
private val ROW = RecordsDeclaration {
    template(
        VALUES, "Values of the columns, in the order of `columns`; the numbers are converted to the CQL type of their " +
                "column, the timestamps are created with toInstant()", required = true
    )
}

/**
 * Binder of the step `cassandra.save`, which saves rows into a table, see [save].
 *
 * ```yaml
 * - cassandra.save:
 *     connect: { servers: [ "localhost:9042" ], keyspace: tracking, datacenterName: datacenter1 }
 *     table: tracker
 *     columns: [ dummy_node_id, event_timestamp, device_name, event_name ]
 *     forEach: input.events
 *     as: event
 *     record:
 *       values: [ 42, "{{ toInstant(event.timestamp) }}", "{{ event.device }}", "{{ event.name }}" ]
 * - verify: input.meters.savedDocuments == input.input.events.size()
 * ```
 *
 * The rows are written either as a literal list in `records`, or once for each item of `forEach`. The output contains
 * the `input` and the `meters` of the save.
 */
@PluginComponent
internal class CassandraSaveBinder : StepBinder {

    override val type = "$NAMESPACE.save"

    override val placement = Placement.NEXT

    override val properties = properties {
        connectProperty()
        template(TABLE, "Name of the table where the rows are saved", required = true)
        template(COLUMNS, "List of the names of the columns where the values are saved", required = true)
        records(ROW, "Rows to save")
        monitoring()
    }

    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val tableTemplate = context.template(node.required(TABLE), VARIABLES)
        val columnsTemplate = context.template(node.required(COLUMNS), VARIABLES)
        val rowsTemplate = context.records(node, ROW, VARIABLES)!!
        return anchor.previous().cassandra().save {
            node[CONNECT]?.let { connect -> connect { context.bindConnection(this, connect.asObject()) } }
            table { stepContext, input -> tableTemplate.evaluate(stepContext.scope(input)).toString() }
            columns { stepContext, input -> columnsTemplate.list(stepContext.scope(input), COLUMNS).map { it.toString() } }
            rows { stepContext, input ->
                rowsTemplate.evaluate(stepContext.scope(input)).map { row ->
                    val values = row[VALUES] as? List<*> ?: throw IllegalArgumentException("The '$VALUES' of a row should be a list")
                    CassandraSaveRow(*values.toTypedArray())
                }
            }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }
}

/**
 * Binder of the step `cassandra.search`, which executes a CQL query for each input and provides the selected rows,
 * see [search].
 *
 * ```yaml
 * - cassandra.search:
 *     connect: { servers: [ "localhost:9042" ], keyspace: tracking, datacenterName: datacenter1 }
 *     query: SELECT * FROM tracker WHERE dummy_node_id = ? ORDER BY event_timestamp ASC
 *     parameters: [ "{{ input.nodeId }}" ]
 * - verify: input.meters.recordsCount > 0
 * ```
 *
 * The output contains the `input`, the `records` and the `meters`. The numeric parameters are converted to the CQL type
 * of their variable.
 */
@PluginComponent
internal class CassandraSearchBinder : StepBinder {

    override val type = "$NAMESPACE.search"

    override val placement = Placement.NEXT

    override val properties = properties {
        connectProperty()
        template(QUERY, "CQL query to execute, whose parameters are written with ?", required = true)
        template(PARAMETERS, "List of the values of the parameters of the query, in their order, defaults to none")
        monitoring()
    }

    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val queryTemplate = context.template(node.required(QUERY), VARIABLES)
        val parametersTemplate = node[PARAMETERS]?.let { context.template(it, VARIABLES) }
        return anchor.previous().cassandra().search {
            node[CONNECT]?.let { connect -> connect { context.bindConnection(this, connect.asObject()) } }
            query { stepContext, input -> queryTemplate.evaluate(stepContext.scope(input)).toString() }
            parametersTemplate?.let { template ->
                @Suppress("UNCHECKED_CAST")
                parameters { stepContext, input -> template.list(stepContext.scope(input), PARAMETERS) as List<Any> }
            }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }
}

@Suppress("UNCHECKED_CAST")
private fun StepAnchor.previous() = (this as StepAnchor.Next).previous as StepSpecification<*, Any?, *>

/**
 * Creates the values of the variables `input` and `context` of the templates.
 */
private fun StepContext<*, *>.scope(input: Any?) =
    EvaluationScope(input, mapOf(EvaluationScope.CONTEXT to StepContextView(this)))

/**
 * Evaluates a template expected to create a list, failing with the [name] of the property otherwise.
 */
private fun Expression<Any?>.list(scope: EvaluationScope, name: String): List<*> =
    evaluate(scope) as? List<*> ?: throw IllegalArgumentException("The value of '$name' should be a list")
