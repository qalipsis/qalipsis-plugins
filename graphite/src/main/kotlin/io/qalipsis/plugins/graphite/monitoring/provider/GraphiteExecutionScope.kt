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

import io.qalipsis.plugins.graphite.monitoring.provider.GraphitePreparedQuery.Companion.CONTEXT_PLACEHOLDER
import io.qalipsis.plugins.graphite.monitoring.provider.GraphitePreparedQuery.Companion.TIMEFRAME_PLACEHOLDER
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteTagExpressions.CAMPAIGN_TAG
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteTagExpressions.SCENARIO_TAG
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteTagExpressions.SCOPE_TAG
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteTagExpressions.TENANT_TAG
import io.qalipsis.plugins.graphite.monitoring.provider.GraphiteTagExpressions.ZONE_TAG
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Execution context of a prepared query: completes the Graphite targets with the tags of the context and
 * rounds the time range to the boundaries of the timeframe, so that the buckets of successive calls are stable.
 *
 * @property resolver converter of the stored campaigns and scenarios into the ones of the context
 * @property start rounded start of the data to consider, inclusive
 * @property end rounded end of the data to consider, inclusive
 * @property timeframeSeconds size of the time-buckets, in seconds, the resolution of Graphite
 *
 * @author Eric Jessé
 */
internal class GraphiteExecutionScope(
    tenant: String,
    campaigns: Collection<String>,
    scenarios: Collection<String>,
    zones: Collection<String>,
    dataType: GraphiteDataType,
    from: Instant,
    until: Instant,
    timeframe: Duration
) {

    val timeframeSeconds = (timeframe.seconds + (if (timeframe.nano > 0) 1 else 0)).coerceAtLeast(1)

    val start: Instant

    val end: Instant

    private val contextArguments: String

    val resolver = TagValuesResolver(campaigns, scenarios)

    init {
        require(campaigns.isNotEmpty()) { "At least one campaign is required" }
        val roundingUnit = roundingUnit(timeframe)
        start = from.truncatedTo(roundingUnit)
        end = until.truncatedTo(roundingUnit).plus(1, roundingUnit)
        contextArguments = GraphiteTagExpressions.additionalArguments(
            contextExpressions(tenant, campaigns, scenarios, zones, dataType)
        )
    }

    /**
     * Instant to pass as `from` to the render API, which excludes it.
     */
    val renderFrom: Instant get() = start.minusSeconds(1)

    /**
     * Completes the target with the execution context.
     */
    fun complete(target: String) = target
        .replace(CONTEXT_PLACEHOLDER, contextArguments)
        .replace(TIMEFRAME_PLACEHOLDER, "${timeframeSeconds}s")

    operator fun contains(instant: Instant) = instant >= start && instant <= end

    /**
     * Start of the time-bucket containing the [instant], aligned on the epoch as Graphite does.
     */
    fun bucketOf(instant: Instant): Instant = Instant.ofEpochSecond(instant.epochSecond - Math.floorMod(instant.epochSecond, timeframeSeconds))

    private fun roundingUnit(timeframe: Duration) = when {
        timeframe <= SECONDS_ROUNDING_LIMIT -> ChronoUnit.SECONDS
        timeframe <= MINUTES_ROUNDING_LIMIT -> ChronoUnit.MINUTES
        else -> ChronoUnit.HOURS
    }

    companion object {

        private val SECONDS_ROUNDING_LIMIT = Duration.ofSeconds(10)

        private val MINUTES_ROUNDING_LIMIT = Duration.ofMinutes(10)

        private const val CAMPAIGN_SCOPE = "campaign"

        private const val PERIOD_SCOPE = "period"

        /**
         * Expressions of the context: the tenant and campaigns are always enforced; for the meters, the
         * absence of scenarios or zones selects the meters aggregated for all of them.
         */
        fun contextExpressions(
            tenant: String,
            campaigns: Collection<String>,
            scenarios: Collection<String>,
            zones: Collection<String>,
            dataType: GraphiteDataType
        ): List<String> {
            val isMeter = dataType == GraphiteDataType.METER
            return listOfNotNull(
                GraphiteTagExpressions.isEqualTo(TENANT_TAG, tenant),
                GraphiteTagExpressions.isIn(CAMPAIGN_TAG, campaigns),
                optionalTagExpression(SCENARIO_TAG, scenarios, isMeter),
                optionalTagExpression(ZONE_TAG, zones, isMeter),
                GraphiteTagExpressions.isIn(SCOPE_TAG, listOf(PERIOD_SCOPE, CAMPAIGN_SCOPE)).takeIf { isMeter }
            )
        }

        private fun optionalTagExpression(tag: String, values: Collection<String>, absentWhenEmpty: Boolean) = when {
            values.isNotEmpty() -> GraphiteTagExpressions.isIn(tag, values)
            absentWhenEmpty -> GraphiteTagExpressions.isAbsent(tag)
            else -> null
        }

        fun isCampaignScope(tags: Map<String, String>) = tags[SCOPE_TAG] == CAMPAIGN_SCOPE
    }
}

/**
 * Since the tags are lower-cased when stored, restores the original campaign keys and scenario names from the
 * ones known in the context; the values already restored from their published originals are kept as is.
 */
internal class TagValuesResolver(campaigns: Collection<String>, scenarios: Collection<String>) {

    private val campaignsByTagValue = campaigns.associateBy(GraphiteTagExpressions::sanitize)

    private val scenariosByTagValue = scenarios.associateBy(GraphiteTagExpressions::sanitize)

    /**
     * Converts the value of the tag `campaign` into the campaign key.
     */
    fun campaign(tagValue: String?) = tagValue?.let { campaignsByTagValue[it] ?: it }

    /**
     * Converts the value of the tag `scenario` into the scenario name.
     */
    fun scenario(tagValue: String?) = tagValue?.let { scenariosByTagValue[it] ?: it }
}
