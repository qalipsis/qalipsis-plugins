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

import java.time.Duration
import java.time.Instant

/**
 * Builder of the parts of the Flux queries depending on the execution context: the filters on tenant,
 * campaigns, scenarios and zones, and the time range rounded to the aggregation timeframe.
 *
 * @author Eric Jessé
 */
internal object FluxExecutionContext {

    private const val SCENARIO_TAG = "scenario"

    private const val ZONE_TAG = "zone"

    private val MINIMAL_TIMEFRAME = Duration.ofMillis(1)

    /**
     * Creates the filters restricting the records to the tenant and the selected campaigns, scenarios and zones.
     *
     * Like in the other implementations of the platform, when no scenario (respectively zone) is selected, only the
     * meters having no scenario (respectively zone) are selected, that is the ones of the whole campaign.
     * The filters on missing tags are applied in a second step, so that the first one can be pushed down
     * to the storage engine.
     */
    fun filters(
        dataType: DataType,
        tenant: String,
        campaigns: Collection<String>,
        scenarios: Collection<String>,
        zones: Collection<String>
    ): String {
        val predicates = listOfNotNull(
            "${FluxLiterals.column(InfluxDbRecordConverter.TENANT_TAG)} == ${FluxLiterals.string(tenant)}",
            anyOf(InfluxDbRecordConverter.CAMPAIGN_TAG, campaigns) ?: "false",
            anyOf(SCENARIO_TAG, scenarios),
            anyOf(ZONE_TAG, zones)
        )
        val missingTags = if (dataType == DataType.METER) {
            listOfNotNull(SCENARIO_TAG.takeIf { scenarios.isEmpty() }, ZONE_TAG.takeIf { zones.isEmpty() })
        } else {
            emptyList()
        }
        return listOfNotNull(
            "|> filter(fn: (r) => ${predicates.joinToString(" and ")})",
            missingTags.takeIf { it.isNotEmpty() }
                ?.joinToString(" and ", "|> filter(fn: (r) => ", ")") { "not exists ${FluxLiterals.column(it)}" }
        ).joinToString("\n  ")
    }

    /**
     * Creates the predicate matching any of the [values] for the tag [tag], considering their escaped variants,
     * or null when [values] is empty.
     */
    fun anyOf(tag: String, values: Collection<String>): String? = values.takeIf { it.isNotEmpty() }
        ?.flatMap(FluxLiterals::tagValueVariants)?.distinct()
        ?.joinToString(" or ", "(", ")") { "${FluxLiterals.column(tag)} == ${FluxLiterals.string(it)}" }

    /**
     * Rounds the time range to the boundaries of the time buckets of [timeframe], aligned on the epoch
     * like the windows of InfluxDB, so that the buckets remain stable between successive executions.
     * The end is exclusive.
     */
    fun roundedRange(from: Instant, until: Instant, timeframe: Duration): Pair<Instant, Instant> {
        val timeframeMillis = timeframe.coerceAtLeast(MINIMAL_TIMEFRAME).toMillis()
        val start = Math.floorDiv(from.toEpochMilli(), timeframeMillis) * timeframeMillis
        val end = (Math.floorDiv(until.toEpochMilli(), timeframeMillis) + 1) * timeframeMillis
        return Instant.ofEpochMilli(start) to Instant.ofEpochMilli(end)
    }

    /**
     * Creates the values of the placeholders common to all the prepared queries.
     */
    fun commonPlaceholders(
        bucket: String,
        range: Pair<Instant, Instant>,
        contextFilters: String
    ): Map<FluxPlaceholders, String> = mapOf(
        FluxPlaceholders.BUCKET to FluxLiterals.string(bucket),
        FluxPlaceholders.START to FluxLiterals.time(range.first),
        FluxPlaceholders.STOP to FluxLiterals.time(range.second),
        FluxPlaceholders.CONTEXT_FILTERS to contextFilters
    )
}
