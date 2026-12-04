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

package io.qalipsis.plugins.elasticsearch.monitoring.events

import io.micronaut.context.annotation.Requirements
import io.micronaut.context.annotation.Requires
import io.micronaut.validation.Validated
import io.qalipsis.api.report.EventMetadataProvider
import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.AbstractElasticsearchDataProvider
import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.ElasticsearchDataClient
import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.ElasticsearchDataClientFactory
import jakarta.inject.Named
import jakarta.inject.Singleton

/**
 * Implementation of [EventMetadataProvider] for the events stored in Elasticsearch.
 *
 * @author Eric Jessé
 */
@Singleton
@Requirements(
    Requires(env = ["standalone", "head"]),
    Requires(beans = [ElasticsearchEventDataProviderConfiguration::class])
)
@Validated
internal class ElasticsearchEventDataProvider(
    @Named(ElasticsearchDataClientFactory.EVENTS_DATA_CLIENT) client: ElasticsearchDataClient
) : AbstractElasticsearchDataProvider(
    client = client,
    schema = EventDocumentSchema,
    excludedTags = setOf("minion", "isexhausted", "istail", "iteration", "previous-step")
), EventMetadataProvider
