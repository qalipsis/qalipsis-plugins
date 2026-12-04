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
import io.qalipsis.api.report.TimeSeriesRecord

/**
 * Converter of a pivoted [FluxRecord] (one column per field) into a [TimeSeriesRecord].
 *
 * @author Eric Jessé
 */
internal abstract class InfluxDbRecordConverter(
    private val fieldNames: (String) -> Boolean,
    private val hiddenTags: Set<String>
) {

    abstract fun convert(record: FluxRecord): TimeSeriesRecord

    /**
     * Returns the unescaped value of the tag [key], or null when not set.
     */
    protected fun tag(record: FluxRecord, key: String): String? =
        (record.values[key] as? String)?.takeIf { it.isNotBlank() }?.let(FluxLiterals::unescapeTagValue)

    /**
     * Returns all the tags of the record that are not fields or already part of the converted record.
     */
    protected fun tags(record: FluxRecord): Map<String, String>? =
        record.values.keys
            .filterNot { it.startsWith(SYSTEM_COLUMN_PREFIX) || it in ANNOTATION_COLUMNS || it in hiddenTags || fieldNames(it) }
            .mapNotNull { key -> tag(record, key)?.let { key to it } }
            .toMap()
            .takeIf { it.isNotEmpty() }

    companion object {

        const val CAMPAIGN_TAG = "campaign"

        const val SCENARIO_TAG = "scenario"

        const val TENANT_TAG = "tenant"

        private const val SYSTEM_COLUMN_PREFIX = "_"

        /**
         * Columns added by the annotated CSV of the Flux response.
         */
        private val ANNOTATION_COLUMNS = setOf("result", "table")
    }
}
