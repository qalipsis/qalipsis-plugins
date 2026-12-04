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

package io.qalipsis.plugins.graphite.monitoring.provider

import io.micronaut.context.annotation.Requirements
import io.micronaut.context.annotation.Requires
import io.micronaut.validation.Validated
import io.qalipsis.api.meters.MeterType
import io.qalipsis.api.meters.Statistic
import io.qalipsis.api.report.DataField
import io.qalipsis.api.report.DataFieldType
import io.qalipsis.api.report.MeterMetadataProvider
import io.qalipsis.plugins.graphite.client.codecs.GraphiteOriginalValues
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteMeterQueryGenerator.Companion.FIELDS
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteMeterQueryGenerator.Companion.FIELDS_BY_MEASUREMENT
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteMeterQueryGenerator.Companion.MEASUREMENT_TAG
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteMeterQueryGenerator.Companion.PERCENTILE_FIELD_PREFIX
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteMeterQueryGenerator.Companion.PERCENTILE_TAG
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteMeterQueryGenerator.Companion.TYPE_TAG
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteMeterQueryGenerator.Companion.percentileField
import jakarta.inject.Named
import jakarta.inject.Singleton
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * Implementation of [MeterMetadataProvider] for the meters stored in Graphite.
 *
 * The fields of the meters are discovered live from the tags of their series (`measurement` and `percentile`),
 * falling back to the complete list of fields when Graphite cannot tell.
 *
 * @author Eric Jessé
 */
@Singleton
@Requirements(
    Requires(env = ["standalone", "head"]),
    Requires(beans = [GraphiteMeterDataProviderConfiguration::class])
)
@Validated
internal class GraphiteMeterDataProvider(
    @Named(GraphiteDataProviderFactory.METERS_CLIENT) client: GraphiteHttpApiClient,
    configuration: GraphiteMeterDataProviderConfiguration
) : AbstractGraphiteDataProvider(
    client = client,
    prefix = configuration.prefix,
    queryGenerator = GraphiteMeterQueryGenerator(configuration.prefix),
    excludedTags = setOf("minion", "dag"),
    technicalTags = setOf(MEASUREMENT_TAG, PERCENTILE_TAG, TYPE_TAG) + GraphiteOriginalValues.ORIGINAL_VALUE_TAGS
), MeterMetadataProvider {

    /**
     * Returns the fields having values for the meter with the given name, or for any meter of the tenant when
     * no name is provided, falling back to all the fields of the meters when none can be found.
     * When the meter is a timer, the fields containing durations get the unit of the timers.
     */
    override suspend fun listFields(tenant: String, name: String?): Collection<DataField> {
        val expressions = campaignDataExpressions(tenant, null) + nameExpressions(name)
        val (discoveredFields, isTimer) = try {
            discoverFields(expressions, name != null)
        } catch (e: Exception) {
            log.warn(e) { "The fields of the meters could not be discovered: ${e.message}" }
            emptyList<DataField>() to false
        }
        val fields = discoveredFields.ifEmpty { FIELDS }
        return if (isTimer) {
            fields.map { field -> if (field.isDuration()) field.copy(unit = TIMER_UNIT.toString()) else field }
        } else {
            fields
        }
    }

    private suspend fun discoverFields(expressions: List<String>, detectTimer: Boolean) = coroutineScope {
        val measurements = async { client.autoCompleteValues(MEASUREMENT_TAG, expressions, MAX_VALUES) }
        val percentiles = async {
            client.autoCompleteValues(
                PERCENTILE_TAG,
                expressions + GraphiteTagExpressions.isEqualTo(MEASUREMENT_TAG, Statistic.PERCENTILE.value),
                MAX_VALUES
            )
        }
        val types = async {
            if (detectTimer) client.autoCompleteValues(TYPE_TAG, expressions, MAX_VALUES) else emptyList()
        }
        val knownFieldNames = measurements.await().mapNotNull { FIELDS_BY_MEASUREMENT[it] }.toSet()
        val fields = FIELDS.filter { it.name in knownFieldNames } + percentiles.await()
            .filter { it.toDoubleOrNull() != null }
            .sortedBy { it.toDouble() }
            .map { DataField(percentileField(it), DataFieldType.NUMBER) }
        fields to (MeterType.TIMER.value in types.await())
    }

    private fun DataField.isDuration() = name in TIMER_DURATION_FIELDS || name.startsWith(PERCENTILE_FIELD_PREFIX)

    private companion object {

        const val MAX_VALUES = 1000

        /**
         * Fields of the timers containing durations, beside the percentiles.
         */
        val TIMER_DURATION_FIELDS = setOf("sum", "mean", "max")

        /**
         * Unit of the durations of the timers, as published by the factories.
         */
        val TIMER_UNIT = TimeUnit.MICROSECONDS
    }
}
