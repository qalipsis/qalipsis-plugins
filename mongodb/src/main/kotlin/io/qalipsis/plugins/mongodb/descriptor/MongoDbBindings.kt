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

import com.mongodb.ConnectionString
import com.mongodb.MongoClientSettings
import com.mongodb.MongoCredential
import com.mongodb.reactivestreams.client.MongoClient
import com.mongodb.reactivestreams.client.MongoClients
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder
import io.qalipsis.api.scenario.descriptor.StepAnchor
import io.qalipsis.api.scenario.descriptor.expression.EvaluationScope
import io.qalipsis.api.scenario.descriptor.expression.StepContextView
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.plugins.mongodb.Sorting
import org.bson.Document

internal const val NAMESPACE = "mongodb"
internal const val CONNECT = "connect"
internal const val DATABASE = "database"
internal const val COLLECTION = "collection"
internal const val QUERY = "query"
internal const val SORT = "sort"
private const val CONNECTION_STRING = "connectionString"
private const val USERNAME = "username"
private const val PASSWORD = "password"
private const val AUTHENTICATION_DATABASE = "authenticationDatabase"
private const val DEFAULT_AUTHENTICATION_DATABASE = "admin"

/**
 * Variables that the templates of the saves and searches can use.
 */
internal val VARIABLES = setOf(EvaluationScope.INPUT, EvaluationScope.CONTEXT)

/**
 * Factory of the clients of the steps, created from the declarative connection settings.
 *
 * @property settings settings of the clients, kept visible to verify the binding
 */
internal class MongoDbClientFactory(val settings: MongoClientSettings) : () -> MongoClient {

    override fun invoke(): MongoClient = MongoClients.create(settings)
}

/**
 * Declares the option `connect`, which replaces the client factory of the Kotlin DSL.
 */
internal fun PropertiesBuilder.connectProperty() = obj(
    CONNECT, "Connection to MongoDB, replacing the one of the defaults as a whole, defaults to mongodb://localhost:27017"
) {
    value(
        CONNECTION_STRING, String::class,
        "Connection string, such as mongodb://localhost:27017, which may contain the credentials", required = true
    )
    value(USERNAME, String::class, "Name of the user, defaults to the one of the connection string")
    value(PASSWORD, String::class, "Password of the user, required with `username`")
    value(AUTHENTICATION_DATABASE, String::class, "Database where the user is defined, defaults to admin")
}

/**
 * Creates the factory of the clients from the option `connect`. The values are known when the scenario is loaded,
 * so that the secrets can be used for the credentials.
 */
internal fun BindingContext.clientFactory(node: ObjectNode): MongoDbClientFactory {
    val connectionStringNode = node.required(CONNECTION_STRING)
    val connectionString = try {
        ConnectionString(value<String>(connectionStringNode))
    } catch (e: IllegalArgumentException) {
        throw connectionStringNode.error("The connection string is not valid: ${e.message}", e)
    }
    val settings = MongoClientSettings.builder().applyConnectionString(connectionString)
    value<String>(node, USERNAME)?.let { username ->
        settings.credential(
            MongoCredential.createCredential(
                username,
                value<String>(node, AUTHENTICATION_DATABASE) ?: DEFAULT_AUTHENTICATION_DATABASE,
                value<String>(node.required(PASSWORD)).toCharArray()
            )
        )
    }
    return MongoDbClientFactory(settings.build())
}

/**
 * Converts the fields of an object into a sorting clause, keeping their order.
 */
internal fun BindingContext.sorting(node: ObjectNode): LinkedHashMap<String, Sorting> =
    node.fields.entries.associateTo(LinkedHashMap()) { (field, order) -> field to value<Sorting>(order) }

/**
 * Converts the evaluation of a template into a sorting clause, failing with the [name] of the property otherwise.
 */
internal fun sorting(value: Any?, name: String): LinkedHashMap<String, Sorting> =
    (value as? Map<*, *> ?: throw IllegalArgumentException("The value of '$name' should be an object"))
        .entries.associateTo(LinkedHashMap()) { (field, order) ->
            field.toString() to (Sorting.entries.firstOrNull { it.name.equals(order.toString(), ignoreCase = true) }
                ?: throw IllegalArgumentException(
                    "The sorting '$order' of '$field' is not valid, expected: ${Sorting.entries.joinToString()}"
                ))
        }

/**
 * Converts an object into a BSON document, failing with the [name] of the property otherwise.
 */
internal fun document(value: Any?, name: String): Document =
    (value as? Map<*, *>)?.toDocument() ?: throw IllegalArgumentException("The value of '$name' should be an object")

private fun Map<*, *>.toDocument(): Document = entries.fold(Document()) { document, (field, value) ->
    document.append(field.toString(), bsonValue(value))
}

/**
 * Converts the nested objects into documents, the other values being encoded by the codecs of the driver.
 */
private fun bsonValue(value: Any?): Any? = when (value) {
    is Map<*, *> -> value.toDocument()
    is List<*> -> value.map(::bsonValue)
    else -> value
}

@Suppress("UNCHECKED_CAST")
internal fun StepAnchor.previous() = (this as StepAnchor.Next).previous as StepSpecification<*, Any?, *>

/**
 * Creates the values of the variables `input` and `context` of the templates.
 */
internal fun StepContext<*, *>.scope(input: Any?) =
    EvaluationScope(input, mapOf(EvaluationScope.CONTEXT to StepContextView(this)))
