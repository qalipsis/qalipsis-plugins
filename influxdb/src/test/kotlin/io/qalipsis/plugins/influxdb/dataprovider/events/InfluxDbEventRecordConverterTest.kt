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

package io.qalipsis.plugins.influxdb.dataprovider.events

import assertk.assertThat
import assertk.assertions.isEqualTo
import com.influxdb.query.FluxRecord
import io.qalipsis.api.report.TimeSeriesEvent
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import org.junit.jupiter.api.Test

internal class InfluxDbEventRecordConverterTest {

    private val converter = InfluxDbEventRecordConverter()

    private val recordTime = Instant.parse("2024-06-01T00:00:00Z")

    @Test
    fun `given a pivoted record when converting then the fields and the tags are mapped`() {
        val record = FluxRecord(0).apply {
            values += mapOf(
                "result" to "_result", "table" to 0L, "_start" to recordTime, "_stop" to recordTime, "_time" to recordTime,
                "_measurement" to "my-event", "level" to "warn", "tenant" to "my-tenant", "campaign" to "c1",
                "scenario" to "my\\ scenario", "step" to "a\\,b", "empty" to "", "message" to "hello", "error" to "boom",
                "date" to "2024-01-01T10:00:00+02:00", "boolean" to true, "number" to "12.5", "duration_nanos" to 1500L,
                "latitude" to 1.2, "_no-value_" to ""
            )
        }

        assertThat(converter.convert(record)).isEqualTo(
            TimeSeriesEvent(
                name = "my-event",
                level = "warn",
                timestamp = recordTime,
                campaign = "c1",
                scenario = "my scenario",
                tags = mapOf("step" to "a,b"),
                message = "hello",
                error = "boom",
                date = Instant.parse("2024-01-01T08:00:00Z"),
                boolean = true,
                number = BigDecimal("12.5"),
                duration = Duration.ofNanos(1500)
            )
        )
    }

    @Test
    fun `given a record with non convertible values when converting then they are ignored`() {
        val record = FluxRecord(0).apply {
            values += mapOf("_time" to recordTime, "_measurement" to "my-event", "number" to "NaN", "date" to "tomorrow")
        }

        assertThat(converter.convert(record)).isEqualTo(TimeSeriesEvent(name = "my-event", level = "", timestamp = recordTime))
    }
}
