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

import com.fasterxml.jackson.databind.JsonNode
import io.qalipsis.api.report.TimeSeriesEvent
import io.qalipsis.api.report.TimeSeriesMeter
import io.qalipsis.api.report.TimeSeriesRecord
import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.QueryDsl.toBigDecimalOrNull
import io.qalipsis.plugins.elasticsearch.monitoring.meters.MeterDocumentSchema
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.Instant

/**
 * Converter of the source of a document into a [TimeSeriesRecord].
 */
internal interface TimeSeriesRecordConverter {

    fun convert(source: JsonNode): TimeSeriesRecord
}

/**
 * Common properties of the records.
 */
private class RecordHeader(source: JsonNode) {

    init {
        check(source.isObject) {
            "The source of the documents is not stored, enable the property store-source of the publisher to retrieve the records"
        }
    }

    val name: String = source.path(DocumentFields.NAME).asText()

    val timestamp: Instant = Instant.ofEpochMilli(source.path(DocumentFields.TIMESTAMP).asLong())

    private val allTags = source.path(DocumentFields.TAGS).fields().asSequence().associate { it.key to it.value.asText() }

    val campaign: String? = allTags[DocumentFields.CAMPAIGN_KEY]

    val scenario: String? = allTags[DocumentFields.SCENARIO_KEY]

    val tags: Map<String, String>? = (allTags - DocumentFields.RESERVED_TAGS).takeIf { it.isNotEmpty() }
}

private fun JsonNode.textOrNull(field: String): String? = path(field).takeIf { it.isValueNode && !it.isNull }?.asText()

/**
 * Converter of the documents of events written by [io.qalipsis.api.events.EventJsonConverter].
 *
 * @author Eric Jessé
 */
internal object TimeSeriesEventRecordConverter : TimeSeriesRecordConverter {

    private const val NANOS_DECIMAL_POSITION = 9

    override fun convert(source: JsonNode): TimeSeriesEvent {
        val header = RecordHeader(source)
        return TimeSeriesEvent(
            name = header.name,
            level = source.path("level").asText(),
            timestamp = header.timestamp,
            campaign = header.campaign,
            scenario = header.scenario,
            tags = header.tags,
            message = source.textOrNull("message"),
            stackTrace = source.textOrNull("stack-trace"),
            error = source.textOrNull("error"),
            date = source.textOrNull("date")?.let { runCatching { Instant.parse(it) }.getOrNull() },
            boolean = source.path("boolean").takeIf { it.isBoolean }?.booleanValue(),
            number = source.path("number").toBigDecimalOrNull(),
            duration = source.path("duration").toBigDecimalOrNull()?.let {
                Duration.ofNanos(it.movePointRight(NANOS_DECIMAL_POSITION).setScale(0, RoundingMode.HALF_UP).toLong())
            }
        )
    }
}

/**
 * Converter of the documents of meters written by [io.qalipsis.plugins.elasticsearch.monitoring.meters.ElasticsearchMeasurementPublisher].
 *
 * @author Eric Jessé
 */
internal object TimeSeriesMeterRecordConverter : TimeSeriesRecordConverter {

    private const val COUNT = "count"

    private const val TOTAL = "total"

    private const val TOTAL_TIME = "total_time"

    private const val MEAN = "mean"

    private const val MAX = "max"

    private const val VALUE = "value"

    private val STANDARD_STATISTICS = setOf(COUNT, TOTAL, TOTAL_TIME, MEAN, MAX, VALUE)

    override fun convert(source: JsonNode): TimeSeriesMeter {
        val header = RecordHeader(source)
        val type = source.path(DocumentFields.METER_TYPE).asText()
        val metrics = readMetrics(source)
        val meter = TimeSeriesMeter(
            name = header.name,
            timestamp = header.timestamp,
            type = type,
            tags = header.tags,
            campaign = header.campaign,
            scenario = header.scenario,
            count = metrics[COUNT]?.toLong()
        )
        return if (type == MeterDocumentSchema.TIMER_TYPE) completeTimer(meter, metrics) else completeOther(meter, metrics)
    }

    private fun completeTimer(meter: TimeSeriesMeter, metrics: Map<String, BigDecimal>) = meter.copy(
        sumDuration = metrics[TOTAL_TIME]?.toDuration(),
        meanDuration = metrics[MEAN]?.toDuration(),
        maxDuration = metrics[MAX]?.toDuration(),
        percentileDurations = metrics.filterKeys(MeterDocumentSchema::isPercentile)
            .map { (key, value) -> percentage(key) to value.toDuration() }.toMap().takeIf { it.isNotEmpty() },
        other = metrics.filterKeys { it !in STANDARD_STATISTICS && !MeterDocumentSchema.isPercentile(it) }
            .takeIf { it.isNotEmpty() }
    )

    private fun completeOther(meter: TimeSeriesMeter, metrics: Map<String, BigDecimal>) = meter.copy(
        sum = metrics[TOTAL],
        mean = metrics[MEAN],
        max = metrics[MAX],
        value = metrics[VALUE],
        other = metrics.filterKeys { it !in STANDARD_STATISTICS }.takeIf { it.isNotEmpty() }
    )

    /**
     * Flattens the array of single-entry objects `metrics` into a map.
     */
    private fun readMetrics(source: JsonNode): Map<String, BigDecimal> =
        source.path(DocumentFields.METRICS).flatMap { it.fields().asSequence().toList() }
            .mapNotNull { (key, value) -> value.toBigDecimalOrNull()?.let { key to it } }
            .toMap()

    /**
     * Converts the key `percentile_99_9` into the percentage `99.9`.
     */
    private fun percentage(key: String): String =
        key.removePrefix(MeterDocumentSchema.PERCENTILE_PREFIX).replace('_', '.').toDouble().toString()

    private fun BigDecimal.toDuration(): Duration = Duration.ofNanos(
        multiply(BigDecimal.valueOf(MeterDocumentSchema.TIMER_UNIT.toNanos(1))).setScale(0, RoundingMode.HALF_UP).toLong()
    )
}
