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

import assertk.assertThat
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import io.lettuce.core.ScoredValue
import io.lettuce.core.XReadArgs
import io.qalipsis.plugins.redis.lettuce.AbstractRedisIntegrationTest
import io.qalipsis.plugins.redis.lettuce.Constants.REDIS_7_DOCKER_IMAGE
import io.qalipsis.runtime.test.QalipsisTestRunner
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.testcontainers.containers.BindMode
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.utility.DockerImageName
import kotlin.math.pow

/**
 * Runs the declarative scenarios of the folder `scenarios`, equivalent to the Kotlin scenarios of the plugin.
 */
internal class RedisLettuceDeclarativeScenarioIntegrationTest : AbstractRedisIntegrationTest(CONTAINER) {

    @BeforeEach
    override fun setUp() {
        super.setUp()
    }

    @Test
    @Timeout(60)
    fun `should run the declarative poll scan scenario`() {
        insertKeyValue("scan-test", "Car")
        insertKeyValue("scan-test1", "Truck")
        insertKeyValue("scan-test2", "Car")

        assertThat(run("yaml-redis-poll-scan")).isEqualTo(0)
    }

    @Test
    @Timeout(60)
    fun `should fail the declarative poll scan scenario when the verification fails`() {
        insertKeyValue("scan-test", "Car")
        insertKeyValue("scan-test1", "Truck")
        insertKeyValue("scan-test2", "Car")

        assertThat(run("yaml-redis-poll-scan", "redis.scan.expected=other")).isNotEqualTo(0)
    }

    @Test
    @Timeout(60)
    fun `should run the declarative poll sscan scenario with a join`() {
        insertSet("test", "alice", "bob", "david")
        insertSet("testout", "bob", "alice", "charles", "david")

        assertThat(run("yaml-redis-poll-sscan")).isEqualTo(0)
    }

    @Test
    @Timeout(60)
    fun `should run the declarative poll hscan scenario with the defaults of the plugin`() {
        insertHash("hscan-test", mapOf("alice" to "red", "cris" to "blue"))

        assertThat(run("yaml-redis-poll-hscan")).isEqualTo(0)
    }

    @Test
    @Timeout(60)
    fun `should run the declarative poll zscan scenario`() {
        insertSortedSet(
            "zscan-test",
            ScoredValue.just(1.0, "alice"),
            ScoredValue.just(2.0, "peter"),
            ScoredValue.just(3.0, "patrick"),
        )

        assertThat(run("yaml-redis-poll-zscan")).isEqualTo(0)
    }

    @Test
    @Timeout(60)
    fun `should run the declarative poll scan scenario with ACL`() {
        insertSet("not-allowed-keys-1", "anything")
        insertSet("allowed-keys-1", "alice")
        insertSet("allowed-keys-2", "bob")

        assertThat(run("yaml-redis-poll-scan-with-acl", withPassword = false)).isEqualTo(0)
    }

    @Test
    @Timeout(60)
    fun `should run the declarative streams consumer scenario`() {
        insertValues("test")

        assertThat(run("yaml-redis-streams-consume")).isEqualTo(0)
    }

    @Test
    @Timeout(60)
    fun `should run the declarative save scenario`() {
        val values = insertValues("test")

        assertThat(run("yaml-redis-save")).isEqualTo(0)

        val commands = connection.sync()
        assertThat(commands.get("value".toByteArray()).decodeToString()).isEqualTo("test")
        assertThat(commands.hget("hash".toByteArray(), "test".toByteArray()).decodeToString()).isEqualTo("test1")
        assertThat(commands.smembers("members".toByteArray()).map { it.decodeToString() })
            .containsExactlyInAnyOrder(*values.toTypedArray())
        assertThat(commands.zcard("ranking".toByteArray())).isEqualTo(values.size.toLong())
    }

    @Test
    @Timeout(60)
    fun `should fail the declarative save scenario when the verification fails`() {
        insertValues("test")

        assertThat(run("yaml-redis-save", "redis.save.failures=1")).isNotEqualTo(0)
    }

    @Test
    @Timeout(60)
    fun `should run the declarative streams producer scenario`() {
        val values = insertValues("test")

        assertThat(run("yaml-redis-streams-produce")).isEqualTo(0)

        val produced = connection.sync().xread(XReadArgs.StreamOffset.from("producer.test".toByteArray(), "0"))
            .map { it.body.entries.single().let { (field, value) -> field.decodeToString() to value.decodeToString() } }
        assertThat(produced).containsExactlyInAnyOrder(*values.map { "test" to it }.toTypedArray())
    }

    private fun run(scenario: String, vararg configuration: String, withPassword: Boolean = true): Int {
        val connection = listOf("redis.nodes=${CONTAINER.host}:${CONTAINER.getMappedPort(REDIS_PORT)}") +
                listOf("redis.password=$REDIS_PASS").filter { withPassword }
        return QalipsisTestRunner.withScenarios(scenario).withEnvironments("scenario")
            .withConfiguration(*(connection + configuration).toTypedArray()).execute()
    }

    companion object {

        @JvmStatic
        @Container
        private val CONTAINER = GenericContainer<Nothing>(DockerImageName.parse(REDIS_7_DOCKER_IMAGE)).apply {
            withCreateContainerCmdModifier { cmd ->
                cmd.hostConfig!!.withMemory(50 * 1024.0.pow(2).toLong()).withCpuCount(2)
            }
            withExposedPorts(REDIS_PORT)
            waitingFor(Wait.forListeningPort())
            withStartupTimeout(DEFAULT_TIMEOUT)
            withClasspathResourceMapping("redis-v6+.conf", "/etc/redis.conf", BindMode.READ_ONLY)
            withCommand("redis-server /etc/redis.conf")
        }
    }
}
