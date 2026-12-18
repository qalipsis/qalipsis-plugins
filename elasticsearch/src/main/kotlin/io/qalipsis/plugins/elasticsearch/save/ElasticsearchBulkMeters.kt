/*
 * QALIPSIS
 * Copyright (C) 2025 AERIS IT Solutions GmbH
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

package io.qalipsis.plugins.elasticsearch.save

import io.micronaut.core.annotation.Introspected
import java.time.Duration

/**
 * Meters of the performed query.
 *
 * @property documentsToSave total documents that are to be saved
 * @property sentBytes total bytes sent to Elasticsearch
 * @property timeToResponse time to until the confirmation of the successful response
 * @property savedDocuments count of saved documents
 * @property failedDocuments count of documents that could not be saved
 *
 * @author Alex Averyanov
 */
@Introspected
data class ElasticsearchBulkMeters(
    val documentsToSave: Int,
    val sentBytes: Long,
    val timeToResponse: Duration,
    val savedDocuments: Int,
    val failedDocuments: Int
)