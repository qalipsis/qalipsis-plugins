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

import com.influxdb.query.FluxRecord
import io.qalipsis.api.query.AggregationQueryExecutionContext
import io.qalipsis.api.query.DataRetrievalQueryExecutionContext
import io.qalipsis.api.query.Page
import io.qalipsis.api.report.TimeSeriesAggregationResult
import io.qalipsis.api.report.TimeSeriesRecord
import io.qalipsis.api.report.TimeSeriesValues
import io.qalipsis.plugins.influxdb.dataprovider.meters.MeterFluxQueryGenerator
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import kotlin.math.ceil
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * Executor of the [InfluxDbPreparedQuery]s, injecting the execution context into the prepared Flux queries.
 *
 * @author Eric Jessé
 */
internal class FluxQueryExecutor(private val queryRunner: InfluxDbQueryRunner) {

    /**
     * Executes the aggregation query, computing the elapsed time of each bucket from the first bucket of its
     * campaign and scope. For the meters, the records of the campaign scope are returned as summary.
     */
    suspend fun aggregate(query: InfluxDbPreparedQuery, context: AggregationQueryExecutionContext): TimeSeriesValues {
        val range = FluxExecutionContext.roundedRange(context.from, context.until, context.aggregationTimeframe)
        val filters = FluxExecutionContext.filters(
            query.dataType, context.tenant, context.campaignsReferences, context.scenariosNames, context.zones
        )
        val placeholders = FluxExecutionContext.commonPlaceholders(queryRunner.bucket, range, filters) +
                (FluxPlaceholders.EVERY to FluxLiterals.duration(context.aggregationTimeframe))
        val scopedResults = toScopedResults(queryRunner.execute(FluxPlaceholders.substitute(query.aggregationQuery, placeholders)))
        return if (query.dataType == DataType.METER) {
            TimeSeriesValues(
                values = scopedResults.filter { it.first != MeterFluxQueryGenerator.CAMPAIGN_SCOPE }.map { it.second },
                summary = scopedResults.firstOrNull { it.first == MeterFluxQueryGenerator.CAMPAIGN_SCOPE }?.second
            )
        } else {
            TimeSeriesValues(values = scopedResults.map { it.second })
        }
    }

    /**
     * Converts the records sorted by campaign and time into results, paired with their scope.
     */
    private fun toScopedResults(records: List<FluxRecord>): List<Pair<String?, TimeSeriesAggregationResult>> {
        val firstBucketsByKey = mutableMapOf<String, Instant>()
        return records.map { record ->
            val start = requireNotNull(record.time) { "The aggregation result has no time" }
            val campaign = record.values[InfluxDbRecordConverter.CAMPAIGN_TAG] as? String
            val scope = record.values[MeterFluxQueryGenerator.SCOPE_TAG] as? String
            val firstBucket = firstBucketsByKey.computeIfAbsent("$campaign:$scope") { start }
            scope to TimeSeriesAggregationResult(
                start = start,
                elapsed = Duration.between(firstBucket, start),
                campaign = campaign,
                value = toBigDecimal(record.value)
            )
        }
    }

    private fun toBigDecimal(value: Any?): BigDecimal? = when (value) {
        is Long -> BigDecimal.valueOf(value)
        is Double -> value.takeIf { it.isFinite() }?.let(BigDecimal::valueOf)
        is Number -> value.toString().toBigDecimalOrNull()
        else -> null
    }

    /**
     * Counts and retrieves the records in parallel, then assembles the requested page.
     */
    suspend fun retrieve(
        query: InfluxDbPreparedQuery,
        context: DataRetrievalQueryExecutionContext,
        converter: InfluxDbRecordConverter
    ): Page<TimeSeriesRecord> = coroutineScope {
        val range = FluxExecutionContext.roundedRange(context.from, context.until, context.aggregationTimeframe)
        val filters = FluxExecutionContext.filters(
            query.dataType, context.tenant, context.campaignsReferences, context.scenariosNames, context.zones
        )
        val placeholders = FluxExecutionContext.commonPlaceholders(queryRunner.bucket, range, filters)
        val size = context.size.coerceAtLeast(1)
        val pagePlaceholders = placeholders + mapOf(
            FluxPlaceholders.DESCENDING to "${!ASCENDING.equals(context.sort?.trim(), ignoreCase = true)}",
            FluxPlaceholders.LIMIT to "$size",
            FluxPlaceholders.OFFSET to "${context.page.coerceAtLeast(0).toLong() * size}"
        )
        val count = async { countRecords(FluxPlaceholders.substitute(query.countQuery, placeholders)) }
        val records = async {
            if (query.pageQuery == null) {
                queryRunner.execute(FluxPlaceholders.substitute(query.retrievalQuery, pagePlaceholders))
            } else {
                retrieveInTimeRangeOfPage(query, query.pageQuery, pagePlaceholders)
            }.map(converter::convert)
        }
        val totalElements = count.await()
        Page(
            page = context.page,
            totalPages = ceil(totalElements.toDouble() / size).toInt(),
            totalElements = totalElements,
            elements = records.await()
        )
    }

    /**
     * Selects the times of the records of the page without pivoting the records, then retrieves the complete
     * records in the time range of the page only.
     *
     * The records sharing the time of the first record of the page but belonging to the previous page are skipped.
     */
    private suspend fun retrieveInTimeRangeOfPage(
        query: InfluxDbPreparedQuery,
        pageQuery: String,
        pagePlaceholders: Map<FluxPlaceholders, String>
    ): List<FluxRecord> {
        val times = queryRunner.execute(FluxPlaceholders.substitute(pageQuery, pagePlaceholders)).mapNotNull { it.time }
        if (times.isEmpty()) {
            return emptyList()
        }
        val rangePlaceholders = pagePlaceholders + mapOf(
            FluxPlaceholders.START to FluxLiterals.time(times.min()),
            FluxPlaceholders.STOP to FluxLiterals.time(times.max().plusNanos(1)),
            FluxPlaceholders.LIMIT to "${Int.MAX_VALUE}",
            FluxPlaceholders.OFFSET to "0"
        )
        val records = queryRunner.execute(FluxPlaceholders.substitute(query.retrievalQuery, rangePlaceholders))
        val firstTime = times.first()
        val recordsOfPreviousPage = records.count { it.time == firstTime } - times.count { it == firstTime }
        return records.drop(recordsOfPreviousPage.coerceAtLeast(0)).take(times.size)
    }

    private suspend fun countRecords(query: String): Long = queryRunner.execute(query).sumOf {
        ((it.value ?: it.values[AbstractFluxQueryGenerator.MEASUREMENT_COLUMN]) as? Number)?.toLong() ?: 0L
    }

    private companion object {

        const val ASCENDING = "asc"
    }
}
