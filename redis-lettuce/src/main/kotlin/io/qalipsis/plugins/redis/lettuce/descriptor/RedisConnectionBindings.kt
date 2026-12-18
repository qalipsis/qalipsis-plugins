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

import io.qalipsis.api.context.StepContext
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder
import io.qalipsis.api.scenario.descriptor.atLeast
import io.qalipsis.api.scenario.descriptor.expression.EvaluationScope
import io.qalipsis.api.scenario.descriptor.expression.StepContextView
import io.qalipsis.api.scenario.descriptor.value
import io.qalipsis.plugins.redis.lettuce.configuration.RedisConnectionConfiguration
import io.qalipsis.plugins.redis.lettuce.configuration.RedisConnectionType

/*
 * Options of the connection shared by the steps and the defaults of the Redis-Lettuce plugin in the declarative scenarios.
 */

internal const val NAMESPACE = "redisLettuce"
internal const val CONNECTION = "connection"
internal const val FLATTEN = "flatten"
private const val NODES = "nodes"
private const val DATABASE = "database"
private const val CONNECTION_TYPE = "redisConnectionType"
private const val AUTH_USER = "authUser"
private const val AUTH_PASSWORD = "authPassword"
private const val MASTER_ID = "masterId"
private const val MAX_DATABASE = 16

/**
 * Declares the option `connection`, see [RedisConnectionConfiguration].
 */
internal fun PropertiesBuilder.connectionProperty() = obj(CONNECTION, "Connection to Redis, defaults to the plugin defaults") {
    values(NODES, String::class, "Nodes as host:port, defaults to [localhost:6379]")
    value(DATABASE, Int::class, "Number of the database between 0 and $MAX_DATABASE, defaults to 0")
    value(CONNECTION_TYPE, RedisConnectionType::class, "Type of the connection: SINGLE, CLUSTER or SENTINEL, defaults to SINGLE")
    value(AUTH_USER, String::class, "User to authenticate with ACL, defaults to none")
    value(AUTH_PASSWORD, String::class, "Password to authenticate, defaults to none")
    value(MASTER_ID, String::class, "Identifier of the master, required for a SENTINEL connection")
}

/**
 * Declares the option `flatten`.
 */
internal fun PropertiesBuilder.flattenProperty() =
    value(FLATTEN, Boolean::class, "Provides the records one by one instead of the whole batch, defaults to false")

/**
 * Applies the option `connection` on top of the current values of [configuration], which may come from the defaults.
 */
internal fun BindingContext.bindConnection(configuration: RedisConnectionConfiguration, node: ObjectNode) {
    node[NODES]?.let { nodes -> configuration.nodes = nodes.asList().items.map { value<String>(it) } }
    atLeast(node, DATABASE, 0)?.let { database ->
        if (database > MAX_DATABASE) {
            throw node.required(DATABASE).error("The value of '$DATABASE' should be at most $MAX_DATABASE")
        }
        configuration.database = database
    }
    value<RedisConnectionType>(node, CONNECTION_TYPE)?.let { configuration.redisConnectionType = it }
    value<String>(node, AUTH_USER)?.let { configuration.authUser = it }
    value<String>(node, AUTH_PASSWORD)?.let { configuration.authPassword = it }
    value<String>(node, MASTER_ID)?.let { configuration.masterId = it }
    if (configuration.redisConnectionType == RedisConnectionType.SENTINEL && configuration.masterId.isBlank()) {
        throw node.error("The property '$MASTER_ID' is expected for a SENTINEL connection")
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

/**
 * Converts a value of a record into the text saved in Redis.
 */
internal fun textOf(field: String, value: Any?): String =
    requireNotNull(value) { "The field '$field' of the record should not be null" }.toString()

/**
 * Converts a value of a record into a map of texts, as the fields of a hash or of a stream entry.
 */
internal fun textsOf(field: String, value: Any?): Map<String, String> {
    require(value is Map<*, *>) { "The field '$field' of the record should be a map, but was ${value?.let { it::class.simpleName }}" }
    return value.entries.associate { (name, fieldValue) -> textOf(field, name) to textOf("$field.$name", fieldValue) }
}
