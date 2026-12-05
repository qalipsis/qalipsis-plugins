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

/**
 * Type of the documents read by the data providers.
 */
internal enum class ElasticsearchDataType {
    EVENTS, METERS
}

/**
 * Paths of the fields of the documents written by the events and meters publishers and used by the read path.
 */
internal object DocumentFields {

    const val TIMESTAMP = "@timestamp"

    const val NAME = "name"

    const val METER_TYPE = "@type"

    const val TAGS = "tags"

    const val TAGS_PREFIX = "tags."

    const val TAG_PREFIX = "tag."

    const val METRICS = "metrics"

    const val METRICS_PREFIX = "metrics."

    const val TENANT_KEY = "tenant"

    const val CAMPAIGN_KEY = "campaign"

    const val SCENARIO_KEY = "scenario"

    const val ZONE_KEY = "zone"

    const val SCOPE_KEY = "scope"

    const val TENANT = TAGS_PREFIX + TENANT_KEY

    const val CAMPAIGN = TAGS_PREFIX + CAMPAIGN_KEY

    const val SCENARIO = TAGS_PREFIX + SCENARIO_KEY

    const val ZONE = TAGS_PREFIX + ZONE_KEY

    const val SCOPE = TAGS_PREFIX + SCOPE_KEY

    /**
     * Value of the scope tag for the periodic snapshots of the meters.
     */
    const val PERIOD_SCOPE = "period"

    /**
     * Value of the scope tag for the cumulative snapshots of the meters, published at the end of the campaign.
     */
    const val CAMPAIGN_SCOPE = "campaign"

    /**
     * Tags extracted from the tags of the records to dedicated properties, never listed as tags.
     */
    val RESERVED_TAGS = setOf(TENANT_KEY, CAMPAIGN_KEY, SCENARIO_KEY)
}
