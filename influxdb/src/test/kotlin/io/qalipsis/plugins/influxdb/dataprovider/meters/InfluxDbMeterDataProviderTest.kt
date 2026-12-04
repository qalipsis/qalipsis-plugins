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

package io.qalipsis.plugins.influxdb.dataprovider.meters

import assertk.assertThat
import assertk.assertions.isEqualTo
import com.fasterxml.jackson.databind.ObjectMapper
import io.mockk.coEvery
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.qalipsis.plugins.influxdb.dataprovider.InfluxDbQueryRunner
import io.qalipsis.test.mockk.WithMockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test

@WithMockk
internal class InfluxDbMeterDataProviderTest {

    @MockK
    private lateinit var queryRunner: InfluxDbQueryRunner

    @MockK
    private lateinit var configuration: InfluxDbMeterDataProviderConfiguration

    @Test
    fun `given metadata queries timing out when listing the fields then all the statistic fields are returned`() =
        runBlocking<Unit> {
            every { queryRunner.bucket } returns "meters"
            every { configuration.prefix } returns "qalipsis."
            coEvery { queryRunner.execute(any()) } coAnswers { withTimeout(1) { delay(1000) }; emptyList() }
            val provider = InfluxDbMeterDataProvider(queryRunner, configuration, ObjectMapper())

            assertThat(provider.listFields("my-tenant", "my-timer")).isEqualTo(MeterFluxQueryGenerator.FIELDS)
        }
}
