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

package io.qalipsis.plugins.influxdb.save

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import com.influxdb.client.domain.WritePrecision
import com.influxdb.client.write.Point
import io.mockk.mockk
import org.junit.jupiter.api.Test
import java.time.Instant

internal class InfluxDBSaveResultTest {

    @Test
    internal fun `given saved points when reading them then their measurement, tags, fields and time are known`() {
        val time = Instant.parse("2026-12-18T10:15:30.123456789Z")
        val points = listOf(
            Point.measurement("moves").addTag("user", "alice").addField("count", 1L).time(time, WritePrecision.MS),
            Point.measurement("summary").addField("total", 2.5).time(time, WritePrecision.NS),
            Point.measurement("other").addField("value", "x")
        )

        val result = InfluxDBSaveResult(Unit, points, mockk())

        assertThat(result.savedPoints).containsExactly(
            InfluxDbSavedPoint("moves", mapOf("user" to "alice"), mapOf("count" to 1L), Instant.parse("2026-12-18T10:15:30.123Z")),
            InfluxDbSavedPoint("summary", emptyMap(), mapOf("total" to 2.5), time),
            InfluxDbSavedPoint("other", emptyMap(), mapOf("value" to "x"), null)
        )
        assertThat(result.savedPoints[0].measurement).isEqualTo("moves")
    }
}
