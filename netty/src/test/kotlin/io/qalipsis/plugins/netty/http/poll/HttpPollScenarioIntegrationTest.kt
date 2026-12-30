/*
 * QALIPSIS
 * Copyright (C) 2026 AERIS IT Solutions GmbH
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

package io.qalipsis.plugins.netty.http.poll

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import io.qalipsis.plugins.netty.http.server.HttpServer
import io.qalipsis.runtime.test.QalipsisTestRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.extension.RegisterExtension

internal class HttpPollScenarioIntegrationTest {

    @Test
    @Timeout(30)
    fun `given a poll step when running the scenario then each minion receives a record built from the former one`() {
        HttpPollScenario.httpPort = httpServer.port
        HttpPollScenario.receivedValues.clear()

        val exitCode = QalipsisTestRunner.withScenarios("netty-http-poll").withEnvironments("scenario").execute()

        assertThat(exitCode).isEqualTo(0)
        assertThat(HttpPollScenario.receivedValues.sorted()).containsExactly(0, 1, 2)
    }

    companion object {

        @JvmField
        @RegisterExtension
        val httpServer = HttpServer.new()
    }
}
