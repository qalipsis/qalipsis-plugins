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

/**
 * Conversion between the names of the events or meters as seen by QALIPSIS and the InfluxDB measurements
 * written by the publishers.
 *
 * The events publisher uses the name of the event as measurement, while the meters publisher prepends a prefix
 * and replaces the spaces with dashes in a lower-cased name.
 *
 * @property prefix prefix of all the measurements
 * @property normalizeNames when true, the names are lower-cased and their spaces replaced by dashes
 *
 * @author Eric Jessé
 */
internal class MeasurementNameCodec(
    private val prefix: String = "",
    private val normalizeNames: Boolean = false
) {

    /**
     * Converts a name into the measurement storing its records.
     */
    fun encode(name: String): String = prefix + normalize(name)

    /**
     * Converts a measurement into the name of the records it stores.
     */
    fun decode(measurement: String): String = measurement.removePrefix(prefix)

    /**
     * Creates the regular expression literal of the measurements matching the name [pattern] with wildcards.
     */
    fun regex(pattern: String): String = FluxLiterals.wildcardRegex(normalize(pattern), prefix)

    /**
     * Creates the regular expression literal matching all the measurements, or null when any is valid.
     */
    fun allMeasurementsRegex(): String? = prefix.takeIf { it.isNotEmpty() }?.let { regex(ANY_NAME) }

    private fun normalize(name: String) = if (normalizeNames) name.replace(" ", "-").lowercase() else name

    private companion object {

        const val ANY_NAME = "*"
    }
}
