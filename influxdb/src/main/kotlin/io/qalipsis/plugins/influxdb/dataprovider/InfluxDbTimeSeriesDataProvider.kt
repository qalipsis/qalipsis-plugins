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

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.context.annotation.Requirements
import io.micronaut.context.annotation.Requires
import io.qalipsis.api.logging.LoggerHelper.logger
import io.qalipsis.api.query.AggregationQueryExecutionContext
import io.qalipsis.api.query.DataRetrievalQueryExecutionContext
import io.qalipsis.api.query.Page
import io.qalipsis.api.report.TimeSeriesDataProvider
import io.qalipsis.api.report.TimeSeriesMeter
import io.qalipsis.api.report.TimeSeriesRecord
import io.qalipsis.api.report.TimeSeriesValues
import io.qalipsis.plugins.influxdb.dataprovider.events.InfluxDbEventRecordConverter
import io.qalipsis.plugins.influxdb.dataprovider.meters.InfluxDbMeterDataProviderConfiguration
import io.qalipsis.plugins.influxdb.dataprovider.meters.InfluxDbMeterRecordConverter
import io.qalipsis.plugins.influxdb.dataprovider.meters.MeterFluxQueryGenerator
import io.qalipsis.plugins.influxdb.dataprovider.meters.meterNameCodec
import jakarta.annotation.Nullable
import jakarta.inject.Named
import jakarta.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * Implementation of [TimeSeriesDataProvider] executing the queries prepared by [InfluxDbEventDataProvider][io.qalipsis.plugins.influxdb.dataprovider.events.InfluxDbEventDataProvider]
 * and [InfluxDbMeterDataProvider][io.qalipsis.plugins.influxdb.dataprovider.meters.InfluxDbMeterDataProvider],
 * serving both events and meters, depending on the type of data of each prepared query.
 *
 * The bean is only created when at least one of the InfluxDB data providers is enabled.
 *
 * @author Eric Jessé
 */
@Singleton
@Requirements(
    Requires(env = ["standalone", "head"]),
    Requires(bean = AbstractInfluxDbDataProvider::class)
)
internal class InfluxDbTimeSeriesDataProvider(
    private val objectMapper: ObjectMapper,
    @Nullable @Named(InfluxDbQueryRunnerFactory.EVENTS_QUERY_RUNNER) private val eventsQueryRunner: InfluxDbQueryRunner?,
    @Nullable @Named(InfluxDbQueryRunnerFactory.METERS_QUERY_RUNNER) private val metersQueryRunner: InfluxDbQueryRunner?,
    @Nullable meterConfiguration: InfluxDbMeterDataProviderConfiguration?
) : TimeSeriesDataProvider {

    private val eventRecordConverter = InfluxDbEventRecordConverter()

    private val metersNameCodec = meterConfiguration?.let(::meterNameCodec)

    private val meterRecordConverter = metersNameCodec?.let(::InfluxDbMeterRecordConverter)

    override suspend fun executeAggregations(
        preparedQueries: Map<String, String>,
        context: AggregationQueryExecutionContext
    ): Map<String, TimeSeriesValues> = executeConcurrently(preparedQueries) { query ->
        FluxQueryExecutor(queryRunner(query.dataType)).aggregate(query, context)
    }

    override suspend fun retrieveRecords(
        preparedQueries: Map<String, String>,
        context: DataRetrievalQueryExecutionContext
    ): Map<String, Page<TimeSeriesRecord>> = executeConcurrently(preparedQueries) { query ->
        val converter = when (query.dataType) {
            DataType.EVENT -> eventRecordConverter
            DataType.METER -> requireNotNull(meterRecordConverter) { METERS_DISABLED_MESSAGE }
        }
        FluxQueryExecutor(queryRunner(query.dataType)).retrieve(query, context, converter)
    }

    override suspend fun retrieveCampaignMeters(
        tenant: String,
        campaignKeys: Collection<String>,
        scenarioNames: Collection<String>
    ): List<TimeSeriesMeter> {
        val queryRunner = metersQueryRunner ?: return emptyList()
        val converter = meterRecordConverter ?: return emptyList()
        val predicates = listOfNotNull(
            "${FluxLiterals.column(InfluxDbRecordConverter.TENANT_TAG)} == ${FluxLiterals.string(tenant)}",
            FluxExecutionContext.anyOf(InfluxDbRecordConverter.CAMPAIGN_TAG, campaignKeys) ?: return emptyList(),
            FluxExecutionContext.anyOf(InfluxDbRecordConverter.SCENARIO_TAG, scenarioNames),
            "${FluxLiterals.column(MeterFluxQueryGenerator.SCOPE_TAG)} == ${FluxLiterals.string(MeterFluxQueryGenerator.CAMPAIGN_SCOPE)}",
            metersNameCodec?.allMeasurementsRegex()?.let { "${FluxLiterals.column(AbstractFluxQueryGenerator.MEASUREMENT_COLUMN)} =~ $it" }
        )
        val query = listOf(
            "from(bucket: ${FluxLiterals.string(queryRunner.bucket)})",
            "|> range(start: $WHOLE_HISTORY_START)",
            "|> filter(fn: (r) => ${predicates.joinToString(" and ")})",
            PIVOT,
            "|> group()",
            """|> sort(columns: ["${AbstractFluxQueryGenerator.MEASUREMENT_COLUMN}", "_time"])"""
        ).joinToString("\n  ")
        return queryRunner.execute(query).map(converter::convert)
    }

    /**
     * InfluxDB does not provide the storage used by a subset of the series: the size is estimated from the count
     * of values stored for the tenant. Returns 0 when the estimation fails.
     */
    override suspend fun retrieveUsedStorage(tenant: String): Long =
        listOfNotNull(eventsQueryRunner, metersQueryRunner).sumOf { estimateUsedStorage(it, tenant) }

    private suspend fun estimateUsedStorage(queryRunner: InfluxDbQueryRunner, tenant: String): Long =
        tryOrNull("estimation of the storage in ${queryRunner.bucket}") {
            val query = listOf(
                "from(bucket: ${FluxLiterals.string(queryRunner.bucket)})",
                "|> range(start: $WHOLE_HISTORY_START)",
                "|> filter(fn: (r) => ${FluxLiterals.column(InfluxDbRecordConverter.TENANT_TAG)} == ${FluxLiterals.string(tenant)})",
                "|> count()",
                "|> group()",
                "|> sum()"
            ).joinToString("\n  ")
            queryRunner.execute(query).sumOf { (it.value as? Number)?.toLong() ?: 0L } * ESTIMATED_BYTES_PER_VALUE
        } ?: 0L

    private fun queryRunner(dataType: DataType): InfluxDbQueryRunner = when (dataType) {
        DataType.EVENT -> requireNotNull(eventsQueryRunner) { "The InfluxDB events provider was not enabled" }
        DataType.METER -> requireNotNull(metersQueryRunner) { METERS_DISABLED_MESSAGE }
    }

    /**
     * Executes all the prepared queries concurrently; a query that fails is logged and excluded from the result,
     * without affecting the others.
     */
    private suspend fun <T : Any> executeConcurrently(
        preparedQueries: Map<String, String>,
        execution: suspend (InfluxDbPreparedQuery) -> T
    ): Map<String, T> = coroutineScope {
        preparedQueries.map { (key, serializedQuery) ->
            async {
                tryOrNull("query $key") {
                    key to execution(InfluxDbPreparedQuery.deserialize(objectMapper, serializedQuery))
                }
            }
        }.awaitAll().filterNotNull().toMap()
    }

    private suspend fun <T> tryOrNull(description: String, block: suspend () -> T): T? = try {
        block()
    } catch (e: TimeoutCancellationException) {
        log.error { "The $description timed out: ${e.message}" }
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.error(e) { "The $description failed: ${e.message}" }
        null
    }

    private companion object {

        const val METERS_DISABLED_MESSAGE = "The InfluxDB meters provider was not enabled"

        /**
         * Start of the time range to read all the data of a campaign or tenant, when no range is provided.
         */
        const val WHOLE_HISTORY_START = "time(v: 0)"

        const val PIVOT = """|> pivot(rowKey: ["_time"], columnKey: ["_field"], valueColumn: "_value")"""

        /**
         * Rough average size of a value stored in InfluxDB, including its timestamp and its share of the series index.
         */
        const val ESTIMATED_BYTES_PER_VALUE = 16L

        val log = logger()
    }
}
