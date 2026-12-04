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

package io.qalipsis.plugins.influxdb.meters

import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.doesNotContain
import assertk.assertions.endsWith
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import io.aerisconsulting.catadioptre.invokeInvisible
import io.mockk.every
import io.mockk.mockk
import io.qalipsis.api.meters.DistributionMeasurementMetric
import io.qalipsis.api.meters.Measurement
import io.qalipsis.api.meters.MeasurementMetric
import io.qalipsis.api.meters.Meter
import io.qalipsis.api.meters.MeterSnapshot
import io.qalipsis.api.meters.MeterType
import io.qalipsis.api.meters.Statistic
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Test

/**
 * Regression tests for [InfluxdbMeasurementPublisher.createRecord].
 * The InfluxDB line protocol rejects `NaN` and `Infinity` tokens with HTTP 400 "invalid number".
 * These tests guard the filter that drops non-finite measurements and the escaping of the special characters.
 */
internal class InfluxdbMeasurementPublisherTest {

    private val publisher =
        InfluxdbMeasurementPublisher(InfluxDbMeasurementConfiguration(), CoroutineScope(Dispatchers.Unconfined))

    private fun snapshot(
        type: MeterType,
        measurements: List<Measurement>,
        name: String = "my-timer",
        tags: Map<String, String> = mapOf("scope" to "period"),
    ): MeterSnapshot {
        val snapshot = mockk<MeterSnapshot>()
        every { snapshot.timestamp } returns Instant.ofEpochMilli(1_000_000L)
        every { snapshot.meterId } returns Meter.Id(name, type, tags)
        every { snapshot.measurements } returns measurements
        return snapshot
    }

    @Test
    internal fun `given timer with NaN percentiles when createRecord then non-finite fields are dropped`() {
        val snapshot = snapshot(
            MeterType.TIMER,
            listOf(
                MeasurementMetric(0.0, Statistic.COUNT),
                MeasurementMetric(0.0, Statistic.TOTAL_TIME),
                MeasurementMetric(0.0, Statistic.MEAN),
                MeasurementMetric(0.0, Statistic.MAX),
                DistributionMeasurementMetric(Double.NaN, Statistic.PERCENTILE, 95.0),
                DistributionMeasurementMetric(Double.NaN, Statistic.PERCENTILE, 99.0),
            )
        )

        val record: String? = publisher.invokeInvisible("createRecord", snapshot)

        assertThat(record).isNotNull().doesNotContain("NaN")
        assertThat(record!!).contains("count=0.0")
        assertThat(record).contains("mean=0.0")
    }

    @Test
    internal fun `given snapshot with only NaN measurements when createRecord then returns null`() {
        val snapshot = snapshot(
            MeterType.TIMER,
            listOf(
                MeasurementMetric(Double.NaN, Statistic.COUNT),
                MeasurementMetric(Double.POSITIVE_INFINITY, Statistic.MEAN),
                MeasurementMetric(Double.NEGATIVE_INFINITY, Statistic.MAX),
            )
        )

        val record: String? = publisher.invokeInvisible("createRecord", snapshot)

        assertThat(record).isNull()
    }

    @Test
    internal fun `given fully finite measurements when createRecord then all fields are kept`() {
        val snapshot = snapshot(
            MeterType.TIMER,
            listOf(
                MeasurementMetric(1.0, Statistic.COUNT),
                MeasurementMetric(2.5, Statistic.MEAN),
                DistributionMeasurementMetric(9.5, Statistic.PERCENTILE, 99.0),
            )
        )

        val record: String? = publisher.invokeInvisible("createRecord", snapshot)

        assertThat(record).isNotNull().doesNotContain("NaN")
        assertThat(record!!).contains("count=1.0")
        assertThat(record).contains("mean=2.5")
        assertThat(record).contains("percentile_99.0=9.5")
    }

    @Test
    internal fun `given a snapshot when createRecord then the record has the timestamp of the snapshot in milliseconds`() {
        val snapshot = snapshot(MeterType.COUNTER, listOf(MeasurementMetric(1.0, Statistic.COUNT)))

        val record: String? = publisher.invokeInvisible("createRecord", snapshot)

        assertThat(record).isNotNull().endsWith(" 1000000")
    }

    @Test
    internal fun `given tag keys and values with special characters when createRecord then they are escaped`() {
        val snapshot = snapshot(
            MeterType.TIMER,
            listOf(MeasurementMetric(1.0, Statistic.COUNT)),
            tags = mapOf("my key=1,2" to "a,b=c d", "plain" to "value")
        )

        val record: String? = publisher.invokeInvisible("createRecord", snapshot)

        assertThat(record).isEqualTo("""qalipsis.my-timer,metric_type=timer,my\ key\=1\,2=a\,b\=c\ d,plain=value count=1.0 1000000""")
    }

    @Test
    internal fun `given measurement name with comma and space when createRecord then it is escaped`() {
        val snapshot = snapshot(
            MeterType.COUNTER,
            listOf(MeasurementMetric(1.0, Statistic.COUNT)),
            name = "my,Counter=1",
            tags = emptyMap()
        )

        val record: String? = publisher.invokeInvisible("createRecord", snapshot)

        assertThat(record).isEqualTo("""qalipsis.my\,counter=1,metric_type=counter count=1.0 1000000""")
    }

    @Test
    internal fun `given tags with blank key or value when createRecord then they are not written`() {
        val snapshot = snapshot(
            MeterType.TIMER,
            listOf(MeasurementMetric(1.0, Statistic.COUNT)),
            tags = mapOf("" to "value", " " to "value", "empty" to "", "blank" to " ", "kept" to "value")
        )

        val record: String? = publisher.invokeInvisible("createRecord", snapshot)

        assertThat(record).isEqualTo("qalipsis.my-timer,kept=value,metric_type=timer count=1.0 1000000")
    }

    @Test
    internal fun `given keys, values and measurement name ending with backslashes when createRecord then they are trimmed`() {
        val snapshot = snapshot(
            MeterType.TIMER,
            listOf(MeasurementMetric(1.0, Statistic.COUNT)),
            name = "my-timer\\\\",
            tags = mapOf("trailing\\\\" to "end\\", "inner" to "a\\,b\\c", "only" to "\\")
        )

        val record: String? = publisher.invokeInvisible("createRecord", snapshot)

        assertThat(record).isEqualTo("""qalipsis.my-timer,inner=a\\,b\c,metric_type=timer,trailing=end count=1.0 1000000""")
    }
}
