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

package io.qalipsis.plugins.influxdb.dataprovider.events

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.context.annotation.Requirements
import io.micronaut.context.annotation.Requires
import io.micronaut.validation.Validated
import io.qalipsis.api.report.EventMetadataProvider
import io.qalipsis.plugins.influxdb.dataprovider.AbstractInfluxDbDataProvider
import io.qalipsis.plugins.influxdb.dataprovider.InfluxDbQueryRunner
import io.qalipsis.plugins.influxdb.dataprovider.InfluxDbQueryRunnerFactory
import io.qalipsis.plugins.influxdb.dataprovider.MeasurementNameCodec
import jakarta.inject.Named
import jakarta.inject.Singleton

/**
 * Implementation of [EventMetadataProvider] for the events stored in InfluxDB.
 *
 * @author Eric Jessé
 */
@Singleton
@Requirements(
    Requires(env = ["standalone", "head"]),
    Requires(beans = [InfluxDbEventDataProviderConfiguration::class])
)
@Validated
internal class InfluxDbEventDataProvider(
    @Named(InfluxDbQueryRunnerFactory.EVENTS_QUERY_RUNNER) queryRunner: InfluxDbQueryRunner,
    objectMapper: ObjectMapper
) : AbstractInfluxDbDataProvider(
    queryRunner = queryRunner,
    queryGenerator = EventFluxQueryGenerator(),
    measurementNameCodec = MeasurementNameCodec(),
    objectMapper = objectMapper,
    excludedTags = EXCLUDED_TAGS
), EventMetadataProvider {

    private companion object {

        /**
         * Tags with a high cardinality, not relevant to build data series.
         */
        val EXCLUDED_TAGS = setOf("minion", "isexhausted", "istail", "iteration", "previous-step")
    }
}
