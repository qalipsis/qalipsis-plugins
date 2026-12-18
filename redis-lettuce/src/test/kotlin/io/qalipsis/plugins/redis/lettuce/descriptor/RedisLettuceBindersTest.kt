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

import assertk.all
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isTrue
import assertk.assertions.prop
import io.mockk.mockk
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.scenario.descriptor.DescriptorException
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.core.scenario.descriptor.TestAssembler
import io.qalipsis.plugins.redis.lettuce.configuration.RedisConnectionConfiguration
import io.qalipsis.plugins.redis.lettuce.configuration.RedisConnectionType
import io.qalipsis.plugins.redis.lettuce.poll.LettucePollStepSpecificationImpl
import io.qalipsis.plugins.redis.lettuce.poll.RedisLettuceScanMethod
import io.qalipsis.plugins.redis.lettuce.save.LettuceSaveStepSpecificationImpl
import io.qalipsis.plugins.redis.lettuce.save.records.HashRecord
import io.qalipsis.plugins.redis.lettuce.save.records.SetRecord
import io.qalipsis.plugins.redis.lettuce.save.records.SortedRecord
import io.qalipsis.plugins.redis.lettuce.save.records.ValueRecord
import io.qalipsis.plugins.redis.lettuce.streams.consumer.LettuceStreamsConsumerOffset
import io.qalipsis.plugins.redis.lettuce.streams.consumer.LettuceStreamsConsumerStepSpecificationImpl
import io.qalipsis.plugins.redis.lettuce.streams.producer.LettuceStreamsProduceRecord
import io.qalipsis.plugins.redis.lettuce.streams.producer.LettuceStreamsProducerStepSpecificationImpl
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.time.Duration

/**
 * Verifies the binding of the Redis-Lettuce steps written in declarative scenarios.
 */
internal class RedisLettuceBindersTest {

    private val context = mockk<StepContext<*, *>>(relaxed = true)

    @Test
    fun `should bind a poll scan step with all its options`() {
        val step = bind<LettucePollStepSpecificationImpl<*>>(
            """
            - redisLettuce.pollScan:
                connection:
                  nodes: [ "redis-1:6379", "redis-2:6380" ]
                  database: 3
                  redisConnectionType: SENTINEL
                  authUser: alice
                  authPassword: secret
                  masterId: my-master
                keyOrPattern: "user-*"
                pollDelay: 2s
                flatten: true
                monitoring: { events: true, meters: false }
            """
        )

        assertThat(step).all {
            transform { it.redisMethod }.isEqualTo(RedisLettuceScanMethod.SCAN)
            transform { it.connection }.isEqualTo(
                RedisConnectionConfiguration(
                    nodes = listOf("redis-1:6379", "redis-2:6380"),
                    database = 3,
                    redisConnectionType = RedisConnectionType.SENTINEL,
                    authUser = "alice",
                    authPassword = "secret",
                    masterId = "my-master"
                )
            )
            transform { it.keyOrPattern }.isEqualTo("user-*")
            transform { it.pollDelay }.isEqualTo(Duration.ofSeconds(2))
            transform { it.flattenOutput }.isTrue()
            transform { it.monitoringConfig.events to it.monitoringConfig.meters }.isEqualTo(true to false)
        }
    }

    @ParameterizedTest
    @MethodSource("pollFunctions")
    fun `should bind each poll step to its scan command with the default options`(function: String, method: RedisLettuceScanMethod) {
        val step = bind<LettucePollStepSpecificationImpl<*>>("- redisLettuce.$function: { keyOrPattern: my-key }")

        assertThat(step).all {
            transform { it.redisMethod }.isEqualTo(method)
            transform { it.keyOrPattern }.isEqualTo("my-key")
            transform { it.connection }.isEqualTo(RedisConnectionConfiguration())
            transform { it.pollDelay }.isEqualTo(Duration.ofSeconds(10))
            transform { it.flattenOutput }.isFalse()
        }
    }

    @Test
    fun `should bind a streams consumer step with all its options`() {
        val step = bind<LettuceStreamsConsumerStepSpecificationImpl>(
            """
            - redisLettuce.streamsConsume:
                connection: { nodes: [ "redis:6379" ], redisConnectionType: CLUSTER, authPassword: secret }
                streamKey: orders
                group: my-group
                offset: LATEST
                concurrency: 5
                flatten: true
                monitoring: { events: false, meters: true }
            """
        )

        assertThat(step).all {
            transform { it.connection }.isEqualTo(
                RedisConnectionConfiguration(
                    nodes = listOf("redis:6379"), redisConnectionType = RedisConnectionType.CLUSTER, authPassword = "secret"
                )
            )
            transform { it.streamKey }.isEqualTo("orders")
            transform { it.groupName }.isEqualTo("my-group")
            transform { it.offset }.isEqualTo(LettuceStreamsConsumerOffset.LATEST)
            transform { it.concurrency }.isEqualTo(5)
            transform { it.flattenOutput }.isTrue()
            transform { it.monitoringConfig.events to it.monitoringConfig.meters }.isEqualTo(false to true)
        }
    }

    @Test
    fun `should apply the defaults of the scenario and override them with the options of the step`() {
        val steps = assembler.assemble(
            scenario = "{ defaults: { redisLettuce: { " +
                    "connection: { nodes: [ \"redis:6379\" ], database: 2, authPassword: secret }, " +
                    "monitoring: { events: true, meters: false } } } }",
            load = "- redisLettuce.pollSscan: { keyOrPattern: my-set, connection: { database: 5 } }",
            background = "[ [ { redisLettuce.streamsConsume: { streamKey: my-stream, group: my-group } } ] ]"
        ).rootSteps.associateBy { it::class }

        val poll = steps.getValue(LettucePollStepSpecificationImpl::class) as LettucePollStepSpecificationImpl<*>
        assertThat(poll.connection).isEqualTo(
            RedisConnectionConfiguration(nodes = listOf("redis:6379"), database = 5, authPassword = "secret")
        )
        assertThat(poll.monitoringConfig.events to poll.monitoringConfig.meters).isEqualTo(true to false)
        val consumer = steps.getValue(LettuceStreamsConsumerStepSpecificationImpl::class) as LettuceStreamsConsumerStepSpecificationImpl
        assertThat(consumer.connection).isEqualTo(
            RedisConnectionConfiguration(nodes = listOf("redis:6379"), database = 2, authPassword = "secret")
        )
    }

    @Test
    fun `should bind a save step with a literal list of records of each type`() = runTest {
        val step = bindNext<LettuceSaveStepSpecificationImpl<Any?>>(
            """
            - redisLettuce.save:
                connection: { nodes: [ "redis:6379" ], database: 1 }
                records:
                  - { key: "user-{{ input.id }}", value: "{{ input.name }}" }
                  - { type: sadd, key: users, value: "{{ input.name }}" }
                  - { type: HSET, key: colors, value: { color: "{{ input.color }}", size: "{{ input.id }}" } }
                  - { type: ZADD, key: scores, score: "{{ input.score }}", value: "{{ input.name }}" }
                monitoring: { events: true, meters: false }
            """
        )

        assertThat(step).all {
            transform { it.connectionConfiguration }.isEqualTo(RedisConnectionConfiguration(nodes = listOf("redis:6379"), database = 1))
            transform { it.monitoringConfig.events to it.monitoringConfig.meters }.isEqualTo(true to false)
        }
        assertThat(step.recordsFactory(context, INPUT)).isEqualTo(
            listOf(
                ValueRecord("user-7", "alice"),
                SetRecord("users", "alice"),
                HashRecord("colors", mapOf("color" to "red", "size" to "7")),
                SortedRecord("scores", 2.5 to "alice")
            )
        )
    }

    @Test
    fun `should bind a save step with a record for each item of a list`() = runTest {
        val step = bindNext<LettuceSaveStepSpecificationImpl<Any?>>(
            """
            - redisLettuce.save:
                forEach: input.tags
                as: tag
                record: { type: "{{ tag.type }}", key: "{{ input.name }}-tags", value: "{{ tag.name }}" }
            """
        )

        assertThat(step.connectionConfiguration).isEqualTo(RedisConnectionConfiguration())
        assertThat(step.recordsFactory(context, INPUT)).isEqualTo(
            listOf(SetRecord("alice-tags", "admin"), ValueRecord("alice-tags", "user"))
        )
    }

    @Test
    fun `should refuse a saved hash whose value is not a map`() = runTest {
        val step = bindNext<LettuceSaveStepSpecificationImpl<Any?>>(
            "- redisLettuce.save: { records: [ { type: HSET, key: colors, value: \"{{ input.name }}\" } ] }"
        )

        assertThat(runCatching { step.recordsFactory(context, INPUT) }.exceptionOrNull()).isNotNull()
            .isInstanceOf<IllegalArgumentException>()
            .prop(Throwable::message).isEqualTo("The field 'value' of the record should be a map, but was String")
    }

    @Test
    fun `should bind a streams producer step with a literal list of records`() = runTest {
        val step = bindNext<LettuceStreamsProducerStepSpecificationImpl<Any?>>(
            """
            - redisLettuce.streamsProduce:
                connection: { nodes: [ "redis:6379" ], authPassword: secret }
                records:
                  - { key: orders, value: { id: "{{ input.id }}", owner: "{{ input.name }}" } }
                  - { key: "audit", value: "{{ input.tags[0] }}" }
                monitoring: { events: false, meters: true }
            """
        )

        assertThat(step).all {
            transform { it.connection }.isEqualTo(RedisConnectionConfiguration(nodes = listOf("redis:6379"), authPassword = "secret"))
            transform { it.monitoringConfig.events to it.monitoringConfig.meters }.isEqualTo(false to true)
        }
        assertThat(step.recordsFactory(context, INPUT)).isEqualTo(
            listOf(
                LettuceStreamsProduceRecord("orders", mapOf("id" to "7", "owner" to "alice")),
                LettuceStreamsProduceRecord("audit", mapOf("type" to "SADD", "name" to "admin"))
            )
        )
    }

    @Test
    fun `should bind a streams producer step with a record for each item of a list`() = runTest {
        val step = bindNext<LettuceStreamsProducerStepSpecificationImpl<Any?>>(
            "- redisLettuce.streamsProduce: { forEach: input.tags, record: { key: tags, value: { name: \"{{ item.name }}\" } } }"
        )

        assertThat(step.recordsFactory(context, INPUT)).isEqualTo(
            listOf(
                LettuceStreamsProduceRecord("tags", mapOf("name" to "admin")),
                LettuceStreamsProduceRecord("tags", mapOf("name" to "user"))
            )
        )
    }

    @ParameterizedTest
    @MethodSource("errors")
    fun `should refuse a wrong usage with its location`(load: String, message: String) {
        val exception = assertThrows<DescriptorException> { assembler.assemble(load = load.trimIndent()) }

        assertThat(exception.message).isEqualTo("test.yaml:$message")
    }

    @Suppress("UNCHECKED_CAST")
    private fun <S : StepSpecification<*, *, *>> bind(load: String): S =
        assembler.assemble(load = load.trimIndent()).rootSteps.single() as S

    /**
     * Binds the step after a step returning a value, and returns it.
     */
    @Suppress("UNCHECKED_CAST")
    private fun <S : StepSpecification<*, *, *>> bindNext(step: String): S =
        assembler.assemble(load = "- returns: { value: 1 }\n" + step.trimIndent()).rootSteps.single().nextSteps.single() as S

    companion object {

        private val INPUT = mapOf(
            "id" to 7,
            "name" to "alice",
            "color" to "red",
            "score" to 2.5,
            "tags" to listOf(mapOf("type" to "SADD", "name" to "admin"), mapOf("type" to "set", "name" to "user"))
        )

        private lateinit var assembler: TestAssembler

        @BeforeAll
        @JvmStatic
        fun start() {
            assembler = TestAssembler()
        }

        @AfterAll
        @JvmStatic
        fun close() {
            assembler.close()
        }

        @JvmStatic
        fun pollFunctions() = listOf(
            Arguments.of("pollScan", RedisLettuceScanMethod.SCAN),
            Arguments.of("pollSscan", RedisLettuceScanMethod.SSCAN),
            Arguments.of("pollHscan", RedisLettuceScanMethod.HSCAN),
            Arguments.of("pollZscan", RedisLettuceScanMethod.ZSCAN)
        )

        @JvmStatic
        fun errors() = listOf(
            Arguments.of(
                "- redisLettuce.pollScan:\n    keyOrPattern: a\n    connection: { redisConnectionType: SENTINEL }",
                "7:17: The property 'masterId' is expected for a SENTINEL connection"
            ),
            Arguments.of(
                "- redisLettuce.pollScan:\n    keyOrPattern: a\n    connection: { database: 17 }",
                "7:29: The value of 'database' should be at most 16"
            ),
            Arguments.of(
                "- redisLettuce.pollHscan:\n    keyOrPattern: ' '",
                "6:19: The value of 'keyOrPattern' should not be blank"
            ),
            Arguments.of(
                "- redisLettuce.pollZscan:\n    keyOrPattern: a\n    pollDelay: 0s",
                "7:16: The duration 'pollDelay' should be positive"
            ),
            Arguments.of(
                "- redisLettuce.streamsConsume:\n    streamKey: a\n    group: b\n    concurrency: 0",
                "8:18: The value of 'concurrency' should be at least 1"
            ),
            Arguments.of(
                "- returns: 1\n- redisLettuce.save: { records: [ { type: DEL, key: a, value: b } ] }",
                "6:43: The value of 'type' should be one of SET, SADD, HSET, ZADD"
            ),
            Arguments.of(
                "- returns: 1\n- redisLettuce.save: { records: [ { type: ZADD, key: a, value: b } ] }",
                "6:35: The property 'score' is expected for the records of type ZADD, and only for them"
            ),
            Arguments.of(
                "- returns: 1\n- redisLettuce.save: { forEach: input, record: { key: a, value: b, score: 1 } }",
                "6:48: The property 'score' is expected for the records of type ZADD, and only for them"
            ),
            Arguments.of(
                "- returns: 1\n- redisLettuce.streamsProduce: { records: [ { key: a } ] }",
                "6:45: The property 'value' is missing"
            )
        )
    }
}
