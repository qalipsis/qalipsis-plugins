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

import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.DocumentField
import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.DocumentSchema
import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.ElasticsearchDataType
import io.qalipsis.plugins.elasticsearch.monitoring.dataprovider.FieldKind
import java.util.concurrent.TimeUnit

/**
 * Schema of the events documents, as written by [io.qalipsis.api.events.EventJsonConverter]
 * and mapped by the template `events/index-template-*.json`.
 *
 * @author Eric Jessé
 */
internal object EventDocumentSchema : DocumentSchema(
    dataType = ElasticsearchDataType.EVENTS,
    fields = listOf(
        DocumentField("level", "level", FieldKind.NORMALIZED_KEYWORD),
        DocumentField("message", "message", FieldKind.NORMALIZED_KEYWORD),
        DocumentField("error", "error", FieldKind.NORMALIZED_KEYWORD),
        DocumentField("stack-trace", "stack-trace", FieldKind.TEXT),
        DocumentField("boolean", "boolean", FieldKind.BOOLEAN),
        DocumentField("number", "number", FieldKind.NUMBER),
        DocumentField("date", "date", FieldKind.DATE),
        // The events converter writes the durations as decimal seconds.
        DocumentField("duration", "duration", FieldKind.NUMBER, TimeUnit.SECONDS.toString()),
        DocumentField("point", "point", FieldKind.OBJECT),
        DocumentField("numeric-range", "numeric-range", FieldKind.OBJECT),
        DocumentField("values", "values", FieldKind.KEYWORD),
        DocumentField("value", "value", FieldKind.OBJECT, filterPath = "value.keyword", filterKind = FieldKind.KEYWORD)
    )
)
