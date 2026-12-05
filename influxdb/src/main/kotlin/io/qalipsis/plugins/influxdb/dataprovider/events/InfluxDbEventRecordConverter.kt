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

import com.influxdb.query.FluxRecord
import io.qalipsis.api.report.TimeSeriesEvent
import io.qalipsis.plugins.influxdb.dataprovider.InfluxDbRecordConverter
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZonedDateTime

/**
 * Converter of the pivoted records of events into [TimeSeriesEvent]s.
 *
 * @author Eric Jessé
 */
internal class InfluxDbEventRecordConverter : InfluxDbRecordConverter(
    fieldNames = { EventFluxQueryGenerator.isEventField(it) || it == NO_VALUE_FIELD },
    hiddenTags = setOf(
        InfluxDbRecordConverter.TENANT_TAG,
        InfluxDbRecordConverter.CAMPAIGN_TAG,
        InfluxDbRecordConverter.SCENARIO_TAG,
        LEVEL_TAG
    )
) {

    override fun convert(record: FluxRecord): TimeSeriesEvent = TimeSeriesEvent(
        name = record.measurement.orEmpty(),
        level = tag(record, LEVEL_TAG).orEmpty(),
        timestamp = requireNotNull(record.time) { "The record has no time" },
        campaign = tag(record, CAMPAIGN_TAG),
        scenario = tag(record, SCENARIO_TAG),
        tags = tags(record),
        message = text(record, "message"),
        error = text(record, "error"),
        date = text(record, "date")?.let(::parseInstant),
        boolean = record.values["boolean"]?.let { "$it".toBooleanStrictOrNull() },
        number = text(record, EventFluxQueryGenerator.NUMBER_FIELD)?.toBigDecimalOrNull(),
        duration = (record.values[DURATION_FIELD] as? Number)?.let { Duration.ofNanos(it.toLong()) }
    )

    private fun text(record: FluxRecord, field: String) = record.values[field]?.let { "$it" }?.takeIf { it.isNotBlank() }

    /**
     * Parses the textual representation of a date-time with a known offset, returning null when not possible.
     */
    private fun parseInstant(value: String): Instant? = DATE_PARSERS.firstNotNullOfOrNull { parser ->
        runCatching { parser(value) }.getOrNull()
    }

    private companion object {

        const val LEVEL_TAG = "level"

        const val DURATION_FIELD = "duration_nanos"

        /**
         * Field written by the publisher when the event has no value.
         */
        const val NO_VALUE_FIELD = "_no-value_"

        val DATE_PARSERS: List<(String) -> Instant> = listOf(
            Instant::parse,
            { OffsetDateTime.parse(it).toInstant() },
            { ZonedDateTime.parse(it).toInstant() }
        )
    }
}
