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

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import com.mongodb.client.MongoClients
import io.qalipsis.plugins.mongodb.Constants
import io.qalipsis.runtime.test.QalipsisTestRunner
import io.qalipsis.test.io.readResourceLines
import org.bson.Document
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.testcontainers.containers.MongoDBContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import java.time.Duration
import java.time.Instant
import java.util.Date
import kotlin.math.pow

/**
 * Runs the declarative scenarios of the folder `scenarios`, equivalent to the Kotlin scenarios and
 * integration tests of the plugin.
 */
@Testcontainers
internal class MongoDbDeclarativeScenarioIntegrationTest {

    @BeforeEach
    fun setUp() {
        MongoClients.create(url()).use { client ->
            client.getDatabase(POLL_DATABASE).drop()
            client.getDatabase(SAVE_DATABASE).drop()
        }
    }

    @Test
    @Timeout(40)
    fun `should run the declarative poll scenario`() {
        populateMoves()

        val exitCode = run()

        assertThat(exitCode).isEqualTo(0)
    }

    @Test
    @Timeout(40)
    fun `should fail when the verification of the joined records fails`() {
        populateMoves()

        // The entries are joined with themselves, so that the durations of the stays are zero.
        val exitCode = run("mongodb.exit.action=IN")

        assertThat(exitCode).isNotEqualTo(0)
    }

    @Test
    @Timeout(40)
    fun `should run the declarative save and search scenario`() {
        val exitCode = run(scenario = "yaml-mongodb-save-search")

        assertThat(exitCode).isEqualTo(0)
    }

    @Test
    @Timeout(40)
    fun `should fail when the verification of the searched documents fails`() {
        // Only 3 of the saved documents match the searched time.
        val exitCode = run("mongodb.search.count=4", scenario = "yaml-mongodb-save-search")

        assertThat(exitCode).isNotEqualTo(0)
    }

    private fun run(vararg configuration: String, scenario: String = "yaml-mongodb-poll") =
        QalipsisTestRunner.withScenarios(scenario)
            .withConfiguration("mongodb.url=${url()}", *configuration)
            .execute()

    /**
     * Inserts the moves of the users in the building, as the Kotlin scenario does, the timestamps being dates.
     */
    private fun populateMoves() {
        val documents = readResourceLines(MOVES).map { line ->
            val (timestamp, action, username) = line.split(",")
            Document("timestamp", Date.from(Instant.parse(timestamp))).append("action", action).append("username", username)
        }
        MongoClients.create(url()).use { it.getDatabase(POLL_DATABASE).getCollection(POLL_COLLECTION).insertMany(documents) }
    }

    private fun url() = "mongodb://localhost:${mongodb.getMappedPort(MONGODB_PORT)}"

    companion object {

        private const val MONGODB_PORT = 27017

        private const val POLL_DATABASE = "the-db"

        private const val POLL_COLLECTION = "moves"

        private const val SAVE_DATABASE = "db"

        private const val MOVES = "input/building-moves.csv"

        @Container
        @JvmStatic
        private val mongodb = MongoDBContainer(DockerImageName.parse(Constants.DOCKER_IMAGE))
            .apply {
                waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofSeconds(30)))
                withCreateContainerCmdModifier { cmd ->
                    cmd.hostConfig!!.withMemory(512 * 1024.0.pow(2).toLong()).withCpuCount(2)
                }
            }
    }
}
