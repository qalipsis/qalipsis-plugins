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

package io.qalipsis.plugins.mongodb.descriptor

import io.qalipsis.api.annotations.PluginComponent
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.Placement
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder.Companion.MONITORING
import io.qalipsis.api.scenario.descriptor.RecordsDeclaration
import io.qalipsis.api.scenario.descriptor.StepAnchor
import io.qalipsis.api.scenario.descriptor.StepBinder
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.records
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.plugins.mongodb.mongodb
import io.qalipsis.plugins.mongodb.save.save
import io.qalipsis.plugins.mongodb.search.search
import org.bson.Document

private const val DOCUMENT = "document"

/**
 * Format of a document to save.
 */
private val DOCUMENT_RECORD = RecordsDeclaration {
    template(DOCUMENT, "Document to save, as an object whose values can be templates", required = true)
}

/**
 * Binder of the step `mongodb.save`, which inserts documents into a collection, see [save].
 *
 * ```yaml
 * - mongodb.save:
 *     connect: { connectionString: "mongodb://localhost:27017" }
 *     database: shop
 *     collection: "{{ input.collection }}"
 *     forEach: input.moves
 *     as: move
 *     record:
 *       document: { timestamp: "{{ toInstant(move.timestamp) }}", action: IN, username: "{{ move.username }}" }
 * - verify: input.meters.savedRecords == input.input.moves.size()
 * ```
 *
 * The documents are written either as a literal list in `records`, or once for each item of `forEach`. The output
 * contains the `input` and the `meters`.
 */
@PluginComponent
internal class MongoDbSaveBinder : StepBinder {

    override val type = "$NAMESPACE.save"

    override val placement = Placement.NEXT

    override val properties = properties {
        connectProperty()
        template(DATABASE, "Name of the database", required = true)
        template(COLLECTION, "Name of the collection", required = true)
        records(DOCUMENT_RECORD, "Documents to save")
        monitoring()
    }

    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val databaseTemplate = context.template(node.required(DATABASE), VARIABLES)
        val collectionTemplate = context.template(node.required(COLLECTION), VARIABLES)
        val documentsTemplate = context.records(node, DOCUMENT_RECORD, VARIABLES)!!
        return anchor.previous().mongodb().save {
            node[CONNECT]?.let { connect(context.clientFactory(it.asObject())) }
            query {
                database { stepContext, input -> databaseTemplate.evaluate(stepContext.scope(input)).toString() }
                collection { stepContext, input -> collectionTemplate.evaluate(stepContext.scope(input)).toString() }
                documents { stepContext, input ->
                    documentsTemplate.evaluate(stepContext.scope(input)).map { document(it[DOCUMENT], DOCUMENT) }
                }
            }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }
}

/**
 * Binder of the step `mongodb.search`, which searches documents for each input, see [search].
 *
 * ```yaml
 * - mongodb.search:
 *     connect: { connectionString: "mongodb://localhost:27017" }
 *     database: shop
 *     collection: moves
 *     query: { username: "{{ input.username }}", timestamp: { $gte: "{{ toInstant(input.since) }}" } }
 *     sort: { timestamp: DESC }
 * - verify: input.documents.size() > 0 && input.documents[0].username == input.input.username
 * ```
 *
 * The output contains the `input`, the `documents` as maps of the fields by name, and the `meters`.
 */
@PluginComponent
internal class MongoDbSearchBinder : StepBinder {

    override val type = "$NAMESPACE.search"

    override val placement = Placement.NEXT

    override val properties = properties {
        connectProperty()
        template(DATABASE, "Name of the database", required = true)
        template(COLLECTION, "Name of the collection", required = true)
        template(QUERY, "Query selecting the documents, written as a BSON object whose values can be templates, defaults to all")
        template(SORT, "Sorting of the documents, as the order (ASC or DESC) by field, defaults to none")
        monitoring()
    }

    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val databaseTemplate = context.template(node.required(DATABASE), VARIABLES)
        val collectionTemplate = context.template(node.required(COLLECTION), VARIABLES)
        val queryTemplate = node[QUERY]?.let { context.template(it, VARIABLES) }
        val sortTemplate = node[SORT]?.let { context.template(it, VARIABLES) }
        return anchor.previous().mongodb().search {
            node[CONNECT]?.let { connect(context.clientFactory(it.asObject())) }
            search {
                database { stepContext, input -> databaseTemplate.evaluate(stepContext.scope(input)).toString() }
                collection { stepContext, input -> collectionTemplate.evaluate(stepContext.scope(input)).toString() }
                query { stepContext, input ->
                    queryTemplate?.let { document(it.evaluate(stepContext.scope(input)), QUERY) } ?: Document()
                }
                sort { stepContext, input ->
                    sortTemplate?.let { sorting(it.evaluate(stepContext.scope(input)), SORT) } ?: linkedMapOf()
                }
            }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }
}
