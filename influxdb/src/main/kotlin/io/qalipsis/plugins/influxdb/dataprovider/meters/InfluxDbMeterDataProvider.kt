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

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.context.annotation.Requirements
import io.micronaut.context.annotation.Requires
import io.micronaut.validation.Validated
import io.qalipsis.api.logging.LoggerHelper.logger
import io.qalipsis.api.meters.MeterType
import io.qalipsis.api.meters.Statistic
import io.qalipsis.api.report.DataField
import io.qalipsis.api.report.DataFieldType
import io.qalipsis.api.report.MeterMetadataProvider
import io.qalipsis.plugins.influxdb.dataprovider.AbstractInfluxDbDataProvider
import io.qalipsis.plugins.influxdb.dataprovider.FluxLiterals
import io.qalipsis.plugins.influxdb.dataprovider.InfluxDbQueryRunner
import io.qalipsis.plugins.influxdb.dataprovider.InfluxDbQueryRunnerFactory
import io.qalipsis.plugins.influxdb.dataprovider.MeasurementNameCodec
import jakarta.inject.Named
import jakarta.inject.Singleton
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * Implementation of [MeterMetadataProvider] for the meters stored in InfluxDB.
 *
 * Since a meter only writes the fields of its own statistics, the fields are discovered from the schema of
 * the bucket, falling back to the complete list of statistic fields when the schema cannot tell.
 *
 * @author Eric Jessé
 */
@Singleton
@Requirements(
    Requires(env = ["standalone", "head"]),
    Requires(beans = [InfluxDbMeterDataProviderConfiguration::class])
)
@Validated
internal class InfluxDbMeterDataProvider(
    @Named(InfluxDbQueryRunnerFactory.METERS_QUERY_RUNNER) queryRunner: InfluxDbQueryRunner,
    configuration: InfluxDbMeterDataProviderConfiguration,
    objectMapper: ObjectMapper
) : AbstractInfluxDbDataProvider(
    queryRunner = queryRunner,
    queryGenerator = MeterFluxQueryGenerator(meterNameCodec(configuration)),
    measurementNameCodec = meterNameCodec(configuration),
    objectMapper = objectMapper,
    excludedTags = EXCLUDED_TAGS
), MeterMetadataProvider {

    /**
     * Returns the fields actually written for the meter [name], or for all the meters of the tenant when no name
     * is provided, falling back to all the statistic fields. When the meter is a timer, the fields containing
     * durations get the unit of the timers.
     */
    override suspend fun listFields(tenant: String, name: String?): Collection<DataField> = coroutineScope {
        val predicates = metadataPredicates(tenant, name = name)
        val isTimer = async { name != null && tryOrDefault(false) { isTimer(predicates) } }
        val fields = tryOrDefault(emptyList()) { discoverFieldNames(predicates) }
            .filter(MeterFluxQueryGenerator::isMeterField)
            .sorted()
            .map { DataField(it, DataFieldType.NUMBER) }
            .ifEmpty { MeterFluxQueryGenerator.FIELDS }
        if (isTimer.await()) fields.map { if (isDurationField(it.name)) it.copy(unit = TIMER_UNIT) else it } else fields
    }

    private suspend fun discoverFieldNames(predicates: List<String>): List<String> {
        val query = listOf(
            SCHEMA_IMPORT,
            "schema.fieldKeys(bucket: $bucket, predicate: (r) => ${predicates.joinToString(" and ")}, start: $METADATA_START)"
        ).joinToString("\n")
        return queryRunner.execute(query).mapNotNull { it.value as? String }
    }

    private suspend fun isTimer(predicates: List<String>): Boolean {
        val timerPredicate = "${FluxLiterals.column(InfluxDbMeterRecordConverter.TYPE_TAG)} == ${FluxLiterals.string(MeterType.TIMER.value)}"
        return queryRunner.execute(tagValuesQuery(InfluxDbMeterRecordConverter.TYPE_TAG, predicates + timerPredicate, 1)).isNotEmpty()
    }

    private suspend fun <T> tryOrDefault(default: T, block: suspend () -> T): T = try {
        block()
    } catch (e: TimeoutCancellationException) {
        log.warn { "The metadata of the meters could not be read in time: ${e.message}" }
        default
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.warn(e) { "The metadata of the meters could not be read: ${e.message}" }
        default
    }

    private fun isDurationField(name: String) =
        name in TIMER_DURATION_FIELDS || name.startsWith(MeterFluxQueryGenerator.PERCENTILE_PREFIX)

    private companion object {

        /**
         * Tags with a high cardinality, not relevant to build data series.
         */
        val EXCLUDED_TAGS = setOf("minion", "dag")

        /**
         * Fields of the timers containing durations, beside the percentiles.
         */
        val TIMER_DURATION_FIELDS = setOf(Statistic.TOTAL_TIME.value, Statistic.MEAN.value, Statistic.MAX.value)

        /**
         * Unit of the durations recorded by the timers.
         */
        val TIMER_UNIT = TimeUnit.MICROSECONDS.toString()

        val log = logger()
    }
}

/**
 * Creates the codec of the names of the meters, as written by the meters publisher.
 */
internal fun meterNameCodec(configuration: InfluxDbMeterDataProviderConfiguration) =
    MeasurementNameCodec(prefix = configuration.prefix, normalizeNames = true)
