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

package io.qalipsis.plugins.influxdb.descriptor

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import com.influxdb.client.domain.WritePrecision
import com.influxdb.client.write.Point
import io.qalipsis.plugins.influxdb.AbstractInfluxDbIntegrationTest
import io.qalipsis.runtime.test.QalipsisTestRunner
import io.qalipsis.test.io.readResourceLines
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.time.Instant
import java.time.LocalDate

/**
 * Runs the declarative scenarios of the folder `scenarios`, equivalent to the Kotlin scenarios of the plugin.
 */
internal class InfluxDbDeclarativeScenarioIntegrationTest : AbstractInfluxDbIntegrationTest() {

    @BeforeEach
    fun populate() = testDispatcherProvider.run {
        client.getWriteKotlinApi().writePoints(movesInTheBuilding())
    }

    @Test
    @Timeout(30)
    fun `should run the declarative poll scenario`() {
        val exitCode = run("influxdb.url=${influxDBContainer.url}")

        assertThat(exitCode).isEqualTo(0)
    }

    @Test
    @Timeout(30)
    fun `should fail when the verification of the joined records fails`() {
        // David stayed 114 minutes in the building.
        val exitCode = run("influxdb.url=${influxDBContainer.url}", "influxdb.maxStayMinutes=100")

        assertThat(exitCode).isNotEqualTo(0)
    }

    @Test
    @Timeout(30)
    fun `should run the declarative save and search scenario`() {
        val exitCode = run("influxdb.url=${influxDBContainer.url}", scenario = SAVE_SEARCH_SCENARIO)

        assertThat(exitCode).isEqualTo(0)
    }

    @Test
    @Timeout(30)
    fun `should fail when the verification of the searched records fails`() {
        // Each minion saves 3 moves.
        val exitCode = run("influxdb.url=${influxDBContainer.url}", "influxdb.expectedMoves=4", scenario = SAVE_SEARCH_SCENARIO)

        assertThat(exitCode).isNotEqualTo(0)
    }

    private fun run(vararg configuration: String, scenario: String = POLL_SCENARIO) =
        QalipsisTestRunner.withScenarios(scenario).withConfiguration(*configuration).execute()

    private fun movesInTheBuilding(): List<Point> {
        val yesterday = "${LocalDate.now().minusDays(1)}"
        return readResourceLines("input/building-moves.csv").map {
            val (timestamp, action, username) = it.replace("{date}", yesterday).split(",")
            Point.measurement("moves")
                .addTag("action", action)
                .time(Instant.parse(timestamp), WritePrecision.NS)
                .addField("username", username)
        }
    }

    private companion object {

        const val POLL_SCENARIO = "yaml-influxdb-poll"

        const val SAVE_SEARCH_SCENARIO = "yaml-influxdb-save-search"
    }
}
