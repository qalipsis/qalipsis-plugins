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


package io.qalipsis.plugins.jackson.descriptor

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import io.qalipsis.runtime.test.QalipsisTestRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/**
 * Runs the declarative scenarios of the folder `scenarios`, equivalent to the reads of the end-to-end tests of the plugin.
 */
internal class JacksonDeclarativeScenarioIntegrationTest {

    @Test
    @Timeout(30)
    fun `should read the rows of a CSV resource as maps`() {
        assertThat(run("yaml-jackson-csv-to-map")).isEqualTo(0)
    }

    @Test
    @Timeout(30)
    fun `should read the rows of a CSV resource as lists`() {
        assertThat(run("yaml-jackson-csv-to-list")).isEqualTo(0)
    }

    @Test
    @Timeout(30)
    fun `should read the items of a JSON resource as maps`() {
        assertThat(run("yaml-jackson-json-to-map")).isEqualTo(0)
    }

    @Test
    @Timeout(30)
    fun `should fail when the verification of the read items fails`() {
        assertThat(run("yaml-jackson-json-to-map", "jackson.json.names=user-%d")).isNotEqualTo(0)
    }

    private fun run(scenario: String, vararg configuration: String) =
        QalipsisTestRunner.withScenarios(scenario).withConfiguration(*configuration).execute()
}
