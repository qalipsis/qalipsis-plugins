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

package io.qalipsis.plugins.influxdb.dataprovider

import assertk.assertThat
import assertk.assertions.isEqualTo
import java.time.Duration
import java.time.Instant
import org.junit.jupiter.api.Test

internal class FluxExecutionContextTest {

    @Test
    fun `given events when creating the filters then the tenant, campaigns and scenarios are filtered`() {
        assertThat(FluxExecutionContext.filters(DataType.EVENT, "my-tenant", listOf("c1", "c2"), listOf("my scenario"), emptyList()))
            .isEqualTo(
                """|> filter(fn: (r) => r["tenant"] == "my-tenant" and (r["campaign"] == "c1" or r["campaign"] == "c2")""" +
                        """ and (r["scenario"] == "my scenario" or r["scenario"] == "my\\ scenario"))"""
            )
    }

    @Test
    fun `given meters without scenario nor zone when creating the filters then the tags are expected to be missing`() {
        assertThat(FluxExecutionContext.filters(DataType.METER, "my-tenant", listOf("c1"), emptyList(), emptyList()))
            .isEqualTo(
                """|> filter(fn: (r) => r["tenant"] == "my-tenant" and (r["campaign"] == "c1"))""" + "\n  " +
                        """|> filter(fn: (r) => not exists r["scenario"] and not exists r["zone"])"""
            )
        assertThat(FluxExecutionContext.filters(DataType.METER, "my-tenant", listOf("c1"), listOf("s1"), listOf("eu")))
            .isEqualTo("""|> filter(fn: (r) => r["tenant"] == "my-tenant" and (r["campaign"] == "c1") and (r["scenario"] == "s1") and (r["zone"] == "eu"))""")
    }

    @Test
    fun `given no campaign when creating the filters then no record can match`() {
        assertThat(FluxExecutionContext.filters(DataType.EVENT, "my-tenant", emptyList(), emptyList(), emptyList()))
            .isEqualTo("""|> filter(fn: (r) => r["tenant"] == "my-tenant" and false)""")
    }

    @Test
    fun `given a time range when rounding then the boundaries are aligned on the timeframe`() {
        val range = FluxExecutionContext.roundedRange(
            Instant.parse("2024-06-01T00:00:07.300Z"), Instant.parse("2024-06-01T00:01:12Z"), Duration.ofSeconds(10)
        )

        assertThat(range).isEqualTo(Instant.parse("2024-06-01T00:00:00Z") to Instant.parse("2024-06-01T00:01:20Z"))
    }
}
