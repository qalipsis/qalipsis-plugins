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

import io.qalipsis.api.annotations.PluginComponent
import io.qalipsis.api.scenario.descriptor.BindingContext
import io.qalipsis.api.scenario.descriptor.DescriptorNode
import io.qalipsis.api.scenario.descriptor.ObjectNode
import io.qalipsis.api.scenario.descriptor.Placement
import io.qalipsis.api.scenario.descriptor.PropertiesBuilder.Companion.MONITORING
import io.qalipsis.api.scenario.descriptor.RecordsDeclaration
import io.qalipsis.api.scenario.descriptor.ScalarNode
import io.qalipsis.api.scenario.descriptor.StepAnchor
import io.qalipsis.api.scenario.descriptor.StepBinder
import io.qalipsis.api.scenario.descriptor.properties
import io.qalipsis.api.scenario.descriptor.records
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.plugins.redis.lettuce.redisLettuce
import io.qalipsis.plugins.redis.lettuce.save.LettuceSaveRecord
import io.qalipsis.plugins.redis.lettuce.save.RedisLettuceSaveMethod
import io.qalipsis.plugins.redis.lettuce.save.records.HashRecord
import io.qalipsis.plugins.redis.lettuce.save.records.SetRecord
import io.qalipsis.plugins.redis.lettuce.save.records.SortedRecord
import io.qalipsis.plugins.redis.lettuce.save.records.ValueRecord
import io.qalipsis.plugins.redis.lettuce.save.save

private const val TYPE = "type"
private const val KEY = "key"
private const val VALUE = "value"
private const val SCORE = "score"
private const val TEMPLATE_START = "{{"
private val METHODS = RedisLettuceSaveMethod.entries.joinToString()

/**
 * Binder of the step `redisLettuce.save`, which saves records in Redis with the command of their `type`, see [save].
 *
 * ```yaml
 * - redisLettuce.save:
 *     connection: { nodes: [ "localhost:6379" ] }
 *     records:
 *       - { key: "user-{{ input.id }}", value: "{{ input.name }}" }               # SET, the default type
 *       - { type: SADD, key: users, value: "{{ input.name }}" }
 *       - { type: HSET, key: "user-{{ input.id }}-profile", value: { name: "{{ input.name }}", color: "{{ input.color }}" } }
 *       - { type: ZADD, key: scores, score: "{{ input.score }}", value: "{{ input.name }}" }
 * # or one record for each item of a list
 * - redisLettuce.save:
 *     forEach: input.users
 *     as: user
 *     record: { type: SADD, key: users, value: "{{ user.name }}" }
 * ```
 *
 * The output is a `LettuceSaveResult` with the `input`, the `sendingFailures` and the `meters` of the execution.
 */
@PluginComponent
internal class SaveBinder : StepBinder {

    override val type = "$NAMESPACE.save"

    override val placement = Placement.NEXT

    override val properties = properties {
        connectionProperty()
        records(SAVE_RECORD, "Records to save")
        monitoring()
    }

    @Suppress("UNCHECKED_CAST")
    override fun bind(anchor: StepAnchor, node: ObjectNode, context: BindingContext): StepSpecification<*, *, *> {
        val records = context.records(node, SAVE_RECORD, VARIABLES)!!
        recordNodes(node).forEach(::validateLiteralRecord)
        return ((anchor as StepAnchor.Next).previous as StepSpecification<*, Any?, *>).redisLettuce().save {
            node[CONNECTION]?.let { connectionNode -> connection { context.bindConnection(this, connectionNode.asObject()) } }
            records { stepContext, input -> records.evaluate(stepContext.scope(input)).map(::toSaveRecord) }
            node[MONITORING]?.let { monitoring -> monitoring { context.bindMonitoring(this, monitoring) } }
        }
    }

    /**
     * Returns the declared records, the listed ones or the one repeated for each item.
     */
    private fun recordNodes(node: ObjectNode): List<ObjectNode> =
        (node[RecordsDeclaration.RECORDS]?.asList()?.items.orEmpty() + listOfNotNull(node[RecordsDeclaration.RECORD]))
            .map(DescriptorNode::asObject)

    /**
     * Verifies the type of the record and the presence of its score when they are known when the scenario is loaded.
     */
    private fun validateLiteralRecord(record: ObjectNode) {
        val typeNode = record[TYPE]
        if (typeNode != null && (typeNode !is ScalarNode || typeNode.text.contains(TEMPLATE_START))) return
        val method = typeNode?.let {
            methodOrNull((it as ScalarNode).value) ?: throw it.error("The value of '$TYPE' should be one of $METHODS")
        } ?: RedisLettuceSaveMethod.SET
        if ((method == RedisLettuceSaveMethod.ZADD) != (SCORE in record.fields)) {
            throw record.error("The property '$SCORE' is expected for the records of type ZADD, and only for them")
        }
    }

    private fun toSaveRecord(fields: Map<String, Any?>): LettuceSaveRecord<*> {
        val key = textOf(KEY, fields[KEY])
        val value = fields[VALUE]
        val method = fields[TYPE]?.let {
            requireNotNull(methodOrNull(it)) { "The type of record '$it' is not one of $METHODS" }
        } ?: RedisLettuceSaveMethod.SET
        return when (method) {
            RedisLettuceSaveMethod.SET -> ValueRecord(key, textOf(VALUE, value))
            RedisLettuceSaveMethod.SADD -> SetRecord(key, textOf(VALUE, value))
            RedisLettuceSaveMethod.HSET -> HashRecord(key, textsOf(VALUE, value))
            RedisLettuceSaveMethod.ZADD -> SortedRecord(key, scoreOf(fields[SCORE]) to textOf(VALUE, value))
        }
    }

    private fun methodOrNull(type: Any?) = RedisLettuceSaveMethod.entries.firstOrNull { it.name.equals(type?.toString(), true) }

    private fun scoreOf(score: Any?): Double = when (score) {
        is Number -> score.toDouble()
        else -> requireNotNull(score?.toString()?.toDoubleOrNull()) { "The score of the record should be a number, but was '$score'" }
    }

    private companion object {

        val SAVE_RECORD = RecordsDeclaration {
            template(TYPE, "Redis command saving the record: SET, SADD, HSET or ZADD, case insensitive, defaults to SET")
            template(KEY, "Key of the value, set, hash or sorted set", required = true)
            template(
                VALUE, "Value to set, member to add to the set or sorted set, or map of the fields of the hash for HSET",
                required = true
            )
            template(SCORE, "Score of the member, only and required for ZADD")
        }
    }
}
