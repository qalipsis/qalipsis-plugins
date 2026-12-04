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
import com.influxdb.query.FluxRecord
import io.qalipsis.api.report.TimeSeriesMeter
import io.qalipsis.plugins.influxdb.dataprovider.MeasurementNameCodec
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import org.junit.jupiter.api.Test

internal class InfluxDbMeterRecordConverterTest {

    private val converter = InfluxDbMeterRecordConverter(MeasurementNameCodec(prefix = "qalipsis.", normalizeNames = true))

    private val time = Instant.parse("2024-06-01T00:00:00Z")

    private val commonValues = mapOf(
        "result" to "_result", "table" to 0L, "_start" to time, "_stop" to time, "_time" to time,
        "tenant" to "my-tenant", "campaign" to "c1", "scenario" to "s1", "scope" to "period", "step" to "my step"
    )

    @Test
    fun `given a timer record when converting then the values in microseconds are converted to durations`() {
        val record = FluxRecord(0).apply {
            values += commonValues + mapOf(
                "_measurement" to "qalipsis.my-timer", "metric_type" to "timer", "count" to 10.0, "mean" to 1500.5,
                "total_time" to 15005.0, "max" to 3000.0, "percentile_99.0" to 2900.0, "custom" to 2.0
            )
        }

        assertThat(converter.convert(record)).isEqualTo(
            TimeSeriesMeter(
                name = "my-timer",
                timestamp = time,
                type = "timer",
                tags = mapOf("scope" to "period", "step" to "my step"),
                campaign = "c1",
                scenario = "s1",
                count = 10,
                sumDuration = Duration.ofNanos(15_005_000),
                meanDuration = Duration.ofNanos(1_500_500),
                maxDuration = Duration.ofMillis(3),
                percentileDurations = mapOf("99.0" to Duration.ofNanos(2_900_000))
            )
        )
    }

    @Test
    fun `given a summary record when converting then the values are kept as numbers`() {
        val record = FluxRecord(0).apply {
            values += commonValues + mapOf(
                "_measurement" to "qalipsis.my-summary", "metric_type" to "summary", "count" to 3.0, "mean" to 2.5,
                "total" to 7.5, "max" to 4.0, "percentile_75.0" to 3.5
            )
        }

        assertThat(converter.convert(record)).isEqualTo(
            TimeSeriesMeter(
                name = "my-summary",
                timestamp = time,
                type = "summary",
                tags = mapOf("scope" to "period", "step" to "my step"),
                campaign = "c1",
                scenario = "s1",
                count = 3,
                sum = BigDecimal.valueOf(7.5),
                mean = BigDecimal.valueOf(2.5),
                max = BigDecimal.valueOf(4.0),
                other = mapOf("percentile_75.0" to BigDecimal.valueOf(3.5))
            )
        )
    }
}
