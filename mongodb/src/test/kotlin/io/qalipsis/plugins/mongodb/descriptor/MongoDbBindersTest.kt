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

import assertk.Assert
import assertk.all
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isEmpty
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import assertk.assertions.messageContains
import assertk.assertions.prop
import com.mongodb.MongoCredential
import com.mongodb.ServerAddress
import com.mongodb.reactivestreams.client.MongoClient
import io.mockk.every
import io.mockk.mockk
import io.qalipsis.api.context.StepContext
import io.qalipsis.api.scenario.descriptor.DescriptorException
import io.qalipsis.api.steps.StepMonitoringConfiguration
import io.qalipsis.api.steps.StepSpecification
import io.qalipsis.core.scenario.descriptor.TestAssembler
import io.qalipsis.plugins.mongodb.Sorting
import io.qalipsis.plugins.mongodb.poll.MongoDbPollStepSpecificationImpl
import io.qalipsis.plugins.mongodb.save.MongoDbSaveStepSpecificationImpl
import io.qalipsis.plugins.mongodb.search.MongoDbSearchStepSpecificationImpl
import kotlinx.coroutines.test.runTest
import org.bson.Document
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Verifies the binding of the MongoDB steps written in declarative scenarios.
 */
internal class MongoDbBindersTest {

    private val context = mockk<StepContext<*, *>>(relaxed = true) {
        every { minionId } returns "minion-1"
    }

    @Test
    fun `should bind a poll step with all its options and the credentials as secrets`() {
        val step = assembler.assemble(
            load = """
            - mongodb.poll:
                connect:
                  connectionString: mongodb://db.local:27018/?connectTimeoutMS=2000
                  username: shop
                  password: "{{ secret('mongo') }}"
                  authenticationDatabase: users
                database: the-db
                collection: moves
                query: { action: IN, count: { ${'$'}gt: 2 }, tags: [ { name: a } ] }
                sort: { timestamp: ASC, username: DESC }
                tieBreaker: timestamp
                pollDelay: 500ms
                flatten: true
                monitoring: { events: true, meters: false }
            """
        ).rootSteps.single() as MongoDbPollStepSpecificationImpl

        assertThat(step).all {
            transform { it.client }.isClientFactory().all {
                transform { it.settings.clusterSettings.hosts }.containsExactly(ServerAddress("db.local", 27018))
                transform { it.settings.socketSettings.getConnectTimeout(TimeUnit.MILLISECONDS) }
                    .isEqualTo(2000)
                transform { it.settings.credential!! }.all {
                    prop(MongoCredential::getUserName).isEqualTo("shop")
                    prop(MongoCredential::getSource).isEqualTo("users")
                    transform { String(it.password!!) }.isEqualTo("s3cr3t")
                }
            }
            transform { it.searchConfig }.all {
                transform { it.database to it.collection }.isEqualTo("the-db" to "moves")
                transform { it.query }.isEqualTo(
                    Document("action", "IN").append("count", Document("\$gt", 2))
                        .append("tags", listOf(Document("name", "a")))
                )
                transform { it.sort.entries.map { e -> e.key to e.value } }
                    .containsExactly("timestamp" to Sorting.ASC, "username" to Sorting.DESC)
                transform { it.tieBreaker }.isEqualTo("timestamp")
            }
            transform { it.pollPeriod }.isEqualTo(Duration.ofMillis(500))
            transform { it.flattenOutput }.isTrue()
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
        }
    }

    @Test
    fun `should complete the poll step with the defaults of the scenario`() {
        val step = assembler.assemble(
            scenario = "defaults: { mongodb: { connect: { connectionString: \"mongodb://u:{{ secret('mongo') }}@db:27017\" }, " +
                    "monitoring: { meters: false } } }",
            load = """
            - mongodb.poll:
                database: the-db
                collection: moves
                sort: { timestamp: desc }
            """
        ).rootSteps.single() as MongoDbPollStepSpecificationImpl

        assertThat(step).all {
            transform { it.client }.isClientFactory().transform { it.settings.credential!! }.all {
                prop(MongoCredential::getUserName).isEqualTo("u")
                transform { String(it.password!!) }.isEqualTo("s3cr3t")
            }
            transform { it.searchConfig }.all {
                transform { it.query }.isEqualTo(Document())
                transform { it.sort.entries.map { e -> e.key to e.value } }.containsExactly("timestamp" to Sorting.DESC)
                transform { it.tieBreaker }.isEqualTo("timestamp")
            }
            transform { it.pollPeriod }.isEqualTo(Duration.ofSeconds(10))
            transform { it.flattenOutput }.isFalse()
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
        }
    }

    @Test
    fun `should bind a save step with a literal list of documents`() = runTest {
        val step = next<MongoDbSaveStepSpecificationImpl<Any?>>(
            """
            - mongodb.save:
                connect: { connectionString: "mongodb://localhost:27017" }
                database: "{{ input.database }}"
                collection: moves
                records:
                  - document: { timestamp: "{{ toInstant('2020-10-20T12:34:21Z') }}", action: IN, username: "{{ input.name }}" }
                  - document: { action: OUT, by: "{{ context.minionId }}", tags: [ { name: "{{ input.name }}" } ] }
                monitoring: { events: true, meters: false }
            """
        )
        val input = mapOf("database" to "the-db", "name" to "alice")

        assertThat(step).all {
            transform { it.clientBuilder }.isClientFactory().transform { it.settings.clusterSettings.hosts }
                .containsExactly(ServerAddress("localhost", 27017))
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = true, meters = false))
        }
        assertThat(step.queryConfig.database(context, input)).isEqualTo("the-db")
        assertThat(step.queryConfig.collection(context, input)).isEqualTo("moves")
        assertThat(step.queryConfig.documents(context, input)).containsExactly(
            Document("timestamp", Instant.parse("2020-10-20T12:34:21Z")).append("action", "IN").append("username", "alice"),
            Document("action", "OUT").append("by", "minion-1").append("tags", listOf(Document("name", "alice")))
        )
    }

    @Test
    fun `should bind a save step creating a document for each item with the defaults of the scenario`() = runTest {
        val step = next<MongoDbSaveStepSpecificationImpl<Any?>>(
            """
            - mongodb.save:
                database: the-db
                collection: "{{ input.collection }}"
                forEach: input.users
                as: user
                record: { document: { username: "{{ user }}", rank: 1 } }
            """,
            scenario = "defaults: { mongodb: { connect: { connectionString: \"mongodb://db:27019\" } } }"
        )
        val input = mapOf("collection" to "users", "users" to listOf("alice", "bob"))

        assertThat(step.clientBuilder).isClientFactory().transform { it.settings.clusterSettings.hosts }
            .containsExactly(ServerAddress("db", 27019))
        assertThat(step.queryConfig.collection(context, input)).isEqualTo("users")
        assertThat(step.queryConfig.documents(context, input)).containsExactly(
            Document("username", "alice").append("rank", 1), Document("username", "bob").append("rank", 1)
        )
        assertThat(step.queryConfig.documents(context, mapOf("users" to emptyList<String>()))).isEmpty()
    }

    @Test
    fun `should refuse a document that is not an object when executing the save step`() = runTest {
        val step = next<MongoDbSaveStepSpecificationImpl<Any?>>(
            "- mongodb.save: { database: db, collection: col, records: [ { document: \"{{ input }}\" } ] }"
        )

        assertFailure { step.queryConfig.documents(context, "IN") }.messageContains("The value of 'document' should be an object")
    }

    @Test
    fun `should bind a search step with the query and sorting as templates`() = runTest {
        val step = next<MongoDbSearchStepSpecificationImpl<Any?>>(
            """
            - mongodb.search:
                connect: { connectionString: "mongodb://localhost:27017" }
                database: the-db
                collection: "{{ input.collection }}"
                query: { action: "{{ input.action }}", timestamp: { ${'$'}gte: "{{ toInstant(input.since) }}" } }
                sort: { timestamp: DESC, username: asc }
                monitoring: { events: false, meters: true }
            """
        )
        val input = mapOf("collection" to "moves", "action" to "IN", "since" to "2020-10-20T12:00:00Z")

        assertThat(step).all {
            transform { it.clientFactory }.isClientFactory()
            transform { it.monitoringConfig }.isEqualTo(StepMonitoringConfiguration(events = false, meters = true))
        }
        assertThat(step.searchConfig.database(context, input)).isEqualTo("the-db")
        assertThat(step.searchConfig.collection(context, input)).isEqualTo("moves")
        assertThat(step.searchConfig.query(context, input)).isEqualTo(
            Document("action", "IN").append("timestamp", Document("\$gte", Instant.parse("2020-10-20T12:00:00Z")))
        )
        assertThat(step.searchConfig.sort(context, input).entries.map { it.key to it.value })
            .containsExactly("timestamp" to Sorting.DESC, "username" to Sorting.ASC)
    }

    @Test
    fun `should bind a search step without query nor sorting`() = runTest {
        val step = next<MongoDbSearchStepSpecificationImpl<Any?>>("- mongodb.search: { database: db, collection: col }")

        assertThat(step.searchConfig.query(context, Unit)).isEqualTo(Document())
        assertThat(step.searchConfig.sort(context, Unit)).isEmpty()
    }

    @Test
    fun `should refuse an unknown sorting when executing the search step`() = runTest {
        val step = next<MongoDbSearchStepSpecificationImpl<Any?>>(
            "- mongodb.search: { database: db, collection: col, sort: { timestamp: \"{{ input }}\" } }"
        )

        assertFailure { step.searchConfig.sort(context, "UP") }
            .messageContains("The sorting 'UP' of 'timestamp' is not valid, expected: ASC, DESC")
    }

    @Test
    fun `should keep the default client when there is no connection`() {
        val step = assembler.assemble(load = "- mongodb.poll: { database: db, collection: col, sort: { id: ASC } }")
            .rootSteps.single() as MongoDbPollStepSpecificationImpl

        assertThat(step.client).isNotClientFactory()
    }

    @ParameterizedTest
    @MethodSource("errors")
    fun `should refuse a wrong usage with its location`(load: String, message: String) {
        val exception = assertThrows<DescriptorException> { assembler.assemble(load = load.trimIndent()) }

        assertThat(exception.message).isEqualTo("test.yaml:$message")
    }

    /**
     * Binds a step following a root step returning a constant.
     */
    @Suppress("UNCHECKED_CAST")
    private fun <T : StepSpecification<*, *, *>> next(load: String, scenario: String = ""): T =
        assembler.assemble(scenario = scenario, load = "- returns: { value: 1 }\n${load.trimIndent()}")
            .rootSteps.single().nextSteps.single() as T

    private fun Assert<() -> MongoClient>.isClientFactory() = isInstanceOf(MongoDbClientFactory::class)

    private fun Assert<() -> MongoClient>.isNotClientFactory() = given { assertThat(it is MongoDbClientFactory).isFalse() }

    companion object {

        private lateinit var assembler: TestAssembler

        @BeforeAll
        @JvmStatic
        fun start() {
            assembler = TestAssembler("qalipsis.secrets.mongo" to "s3cr3t")
        }

        @AfterAll
        @JvmStatic
        fun close() {
            assembler.close()
        }

        private const val POLL = "- mongodb.poll:\n    database: db\n    collection: col\n"

        private const val NEXT = "- returns: { value: 1 }\n"

        @JvmStatic
        fun errors() = listOf(
            Arguments.of(POLL, "6:5: The property 'sort' is missing"),
            Arguments.of("$POLL    sort: {}", "8:5: The property 'sort' should contain at least one field"),
            Arguments.of("$POLL    sort: { id: UP }", "8:17: The value 'UP' is not a valid Sorting"),
            Arguments.of(
                "$POLL    sort: { id: ASC, time: ASC }\n    tieBreaker: time",
                "9:5: The tie-breaker should be the first field of 'sort'"
            ),
            Arguments.of("$POLL    sort: { id: ASC }\n    pollDelay: 0s", "9:16: The duration 'pollDelay' should be positive"),
            Arguments.of(
                "$POLL    sort: { id: ASC }\n    connect: { connectionString: http://db }",
                "9:34: The connection string is not valid: The connection string is invalid. Connection strings must start with " +
                        "either 'mongodb://' or 'mongodb+srv://"
            ),
            Arguments.of(
                "$POLL    sort: { id: ASC }\n    connect: { connectionString: \"mongodb://db\", username: shop }",
                "9:14: The property 'password' is missing"
            ),
            Arguments.of("$POLL    sort: { id: ASC }\n    connect: { username: shop }", "9:14: The property 'connectionString' is missing"),
            Arguments.of("${NEXT}- mongodb.save: { collection: col, records: [ { document: {} } ] }",
                "6:17: The property 'database' is missing"),
            Arguments.of("${NEXT}- mongodb.save: { database: db, collection: col }",
                "6:17: One of the properties records, forEach is expected"),
            Arguments.of("${NEXT}- mongodb.save: { database: db, collection: col, records: [ { } ] }",
                "6:61: The property 'document' is missing"),
            Arguments.of("${NEXT}- mongodb.search: { database: db }", "6:19: The property 'collection' is missing")
        )
    }
}
