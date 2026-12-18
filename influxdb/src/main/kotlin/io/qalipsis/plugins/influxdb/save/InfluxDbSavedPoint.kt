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

import com.influxdb.client.domain.WritePrecision
import com.influxdb.client.write.Point
import io.micronaut.core.annotation.Introspected
import java.lang.reflect.Field
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Readable content of a [Point] saved in InfluxDB, which exposes none of its values.
 *
 * @property measurement name of the measurement
 * @property tags tags of the point
 * @property fields fields of the point
 * @property time time of the point, or `null` when InfluxDB sets it
 */
@Introspected
data class InfluxDbSavedPoint(
    val measurement: String,
    val tags: Map<String, String>,
    val fields: Map<String, Any?>,
    val time: Instant?
) {

    companion object {

        // The client only writes the points as line protocol: their values are read from the fields of the class.
        private val name = field("name")

        private val tags = field("tags")

        private val fields = field("fields")

        private val time = field("time")

        private fun field(name: String): Field = Point::class.java.getDeclaredField(name).apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        fun of(point: Point) = InfluxDbSavedPoint(
            measurement = name.get(point) as String,
            tags = (tags.get(point) as Map<String, String>).toMap(),
            fields = (fields.get(point) as Map<String, Any?>).toMap(),
            time = (time.get(point) as Number?)?.let { toInstant(it.toLong(), point.precision) }
        )

        private fun toInstant(time: Long, precision: WritePrecision): Instant {
            val unit = when (precision) {
                WritePrecision.S -> TimeUnit.SECONDS
                WritePrecision.MS -> TimeUnit.MILLISECONDS
                WritePrecision.US -> TimeUnit.MICROSECONDS
                WritePrecision.NS -> TimeUnit.NANOSECONDS
            }
            val seconds = unit.toSeconds(time)
            return Instant.ofEpochSecond(seconds, unit.toNanos(time) - TimeUnit.SECONDS.toNanos(seconds))
        }
    }
}
