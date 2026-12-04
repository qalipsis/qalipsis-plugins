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

package io.qalipsis.plugins.elasticsearch.monitoring.dataprovider

import assertk.assertThat
import assertk.assertions.isEqualTo
import com.fasterxml.jackson.databind.node.MissingNode
import io.qalipsis.api.report.TimeSeriesEvent
import io.qalipsis.api.report.TimeSeriesMeter
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class TimeSeriesRecordConvertersTest {

    @Test
    fun `given an event document when converting then all the values are read`() {
        // given
        val source = json(
            """{"@timestamp":1767225600000,"name":"My-Event","level":"warn",
                "tags":{"tenant":"t","campaign":"My-Campaign","scenario":"s","key":"value"},
                "message":"hello","error":"boom","stack-trace":"at line","date":"2026-01-01T00:00:01.500Z",
                "boolean":true,"number":12.5,"duration":1.5}"""
        )

        // when
        val event = TimeSeriesEventRecordConverter.convert(source)

        // then
        assertThat(event).isEqualTo(
            TimeSeriesEvent(
                name = "My-Event",
                level = "warn",
                timestamp = Instant.parse("2026-01-01T00:00:00Z"),
                campaign = "My-Campaign",
                scenario = "s",
                tags = mapOf("key" to "value"),
                message = "hello",
                stackTrace = "at line",
                error = "boom",
                date = Instant.parse("2026-01-01T00:00:01.500Z"),
                boolean = true,
                number = BigDecimal("12.5"),
                duration = Duration.ofMillis(1500)
            )
        )
    }

    @Test
    fun `given a timer document when converting then the durations are in microseconds`() {
        // given
        val source = json(
            """{"@timestamp":"1767225600000","name":"my-timer","@type":"timer",
                "tags":{"tenant":"t","campaign":"c","scope":"period"},
                "metrics":[{"count":3.0},{"total_time":3000.0},{"mean":1000.0},{"max":2500.0},{"percentile_99_9":2400.0},{"percentile_75":900.0}]}"""
        )

        // when
        val meter = TimeSeriesMeterRecordConverter.convert(source)

        // then
        assertThat(meter).isEqualTo(
            TimeSeriesMeter(
                name = "my-timer",
                timestamp = Instant.parse("2026-01-01T00:00:00Z"),
                type = "timer",
                tags = mapOf("scope" to "period"),
                campaign = "c",
                count = 3,
                sumDuration = Duration.ofMillis(3),
                meanDuration = Duration.ofMillis(1),
                maxDuration = Duration.ofMillis(2).plusNanos(500_000),
                percentileDurations = mapOf("99.9" to Duration.ofMillis(2).plusNanos(400_000), "75.0" to Duration.ofNanos(900_000))
            )
        )
    }

    @Test
    fun `given a timer document with new and legacy percentile keys when converting then only the valid percentages are decoded`() {
        // given
        val source = json(
            """{"@timestamp":"1767225600000","name":"my-timer","@type":"timer",
                "metrics":[{"count":3.0},{"percentile_90_05":1000.0},{"percentile_0_0001":10.0},{"percentile_905":2000.0}]}"""
        )

        // when
        val meter = TimeSeriesMeterRecordConverter.convert(source)

        // then
        assertThat(meter).isEqualTo(
            TimeSeriesMeter(
                name = "my-timer",
                timestamp = Instant.parse("2026-01-01T00:00:00Z"),
                type = "timer",
                count = 3,
                percentileDurations = mapOf("90.05" to Duration.ofMillis(1), "1.0E-4" to Duration.ofNanos(10_000)),
                other = mapOf("percentile_905" to BigDecimal("2000.0"))
            )
        )
    }

    @Test
    fun `given a summary document when converting then the values are read`() {
        // given
        val source = json(
            """{"@timestamp":1767225600000,"name":"my-summary","@type":"summary",
                "metrics":[{"count":3.0},{"total":30.0},{"mean":10.0},{"max":25.0},{"value":2.0},{"percentile_99":24.0}]}"""
        )

        // when
        val meter = TimeSeriesMeterRecordConverter.convert(source)

        // then
        assertThat(meter).isEqualTo(
            TimeSeriesMeter(
                name = "my-summary",
                timestamp = Instant.parse("2026-01-01T00:00:00Z"),
                type = "summary",
                count = 3,
                sum = BigDecimal("30.0"),
                mean = BigDecimal("10.0"),
                max = BigDecimal("25.0"),
                value = BigDecimal("2.0"),
                other = mapOf("percentile_99" to BigDecimal("24.0"))
            )
        )
    }

    @Test
    fun `given a document without source when converting then an explicit error is thrown`() {
        assertThrows<IllegalStateException> { TimeSeriesEventRecordConverter.convert(MissingNode.getInstance()) }
    }
}
