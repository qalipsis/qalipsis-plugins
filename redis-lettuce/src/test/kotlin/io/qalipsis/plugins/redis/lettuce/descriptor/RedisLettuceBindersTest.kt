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
import assertk.assertions.isTrue
import io.qalipsis.api.scenario.descriptor.DescriptorException
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.core.scenario.descriptor.TestAssembler
import io.qalipsis.plugins.redis.lettuce.configuration.RedisConnectionConfiguration
import io.qalipsis.plugins.redis.lettuce.configuration.RedisConnectionType
import io.qalipsis.plugins.redis.lettuce.poll.LettucePollStepSpecificationImpl
import io.qalipsis.plugins.redis.lettuce.poll.RedisLettuceScanMethod
import io.qalipsis.plugins.redis.lettuce.streams.consumer.LettuceStreamsConsumerOffset
import io.qalipsis.plugins.redis.lettuce.streams.consumer.LettuceStreamsConsumerStepSpecificationImpl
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

    @ParameterizedTest
    @MethodSource("errors")
    fun `should refuse a wrong usage with its location`(load: String, message: String) {
        val exception = assertThrows<DescriptorException> { assembler.assemble(load = load.trimIndent()) }

        assertThat(exception.message).isEqualTo("test.yaml:$message")
    }

    @Suppress("UNCHECKED_CAST")
    private fun <S : StepSpecification<*, *, *>> bind(load: String): S =
        assembler.assemble(load = load.trimIndent()).rootSteps.single() as S

    companion object {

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
            )
        )
    }
}
