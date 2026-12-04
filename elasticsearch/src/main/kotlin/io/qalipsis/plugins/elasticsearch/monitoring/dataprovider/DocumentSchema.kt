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

import io.qalipsis.api.report.DataField
import io.qalipsis.api.report.DataFieldType

/**
 * Kind of the Elasticsearch mapping of a field, driving the translation of the filters and aggregations.
 *
 * @property dataFieldType type of the field as exposed to the UI
 * @property lowercase true when the field is a keyword with the lowercase normalizer of the index templates
 */
internal enum class FieldKind(val dataFieldType: DataFieldType, val lowercase: Boolean = false) {
    NORMALIZED_KEYWORD(DataFieldType.STRING, true),
    KEYWORD(DataFieldType.STRING),
    TEXT(DataFieldType.STRING, true),
    NUMBER(DataFieldType.NUMBER),
    BOOLEAN(DataFieldType.BOOLEAN),
    DATE(DataFieldType.DATE),
    OBJECT(DataFieldType.OBJECT)
}

/**
 * Field of a document, exposed to the data series designer.
 *
 * @property name name of the field as exposed to the UI
 * @property path path of the field in the document, used for the aggregations and existence checks
 * @property kind kind of the mapping of the field at [path]
 * @property unit unit of the values, if relevant
 * @property filterPath path of the field to use in the filters
 * @property filterKind kind of the mapping of the field at [filterPath]
 */
internal data class DocumentField(
    val name: String,
    val path: String,
    val kind: FieldKind,
    val unit: String? = null,
    val filterPath: String = path,
    val filterKind: FieldKind = kind
) {

    val dataField: DataField
        get() = DataField(name, kind.dataFieldType, unit)
}

/**
 * Description of the documents of a type, as written by the corresponding publisher.
 *
 * @author Eric Jessé
 */
internal abstract class DocumentSchema(
    val dataType: ElasticsearchDataType,
    fields: List<DocumentField>
) {

    private val fieldsByName = fields.associateBy { it.name }

    /**
     * Fields that can be used for the aggregations, sorted by name.
     */
    val dataFields: List<DataField> = fields.map(DocumentField::dataField).sortedBy(DataField::name)

    /**
     * Returns the field named [name], or null if it is not a field of the documents.
     */
    open fun resolveField(name: String): DocumentField? = fieldsByName[name]

    /**
     * Returns the field to filter on for a clause named [name]: the name of the record, a field of the documents
     * or, by default, a tag (with the optional prefix `tag.` or `tags.`).
     */
    fun resolveClauseField(name: String): DocumentField = when {
        name.startsWith(DocumentFields.TAGS_PREFIX) -> tagField(name.removePrefix(DocumentFields.TAGS_PREFIX))
        name.startsWith(DocumentFields.TAG_PREFIX) -> tagField(name.removePrefix(DocumentFields.TAG_PREFIX))
        name == DocumentFields.NAME -> NAME_FIELD
        else -> resolveField(name) ?: tagField(name)
    }

    private fun tagField(key: String) =
        DocumentField(key, DocumentFields.TAGS_PREFIX + key, FieldKind.NORMALIZED_KEYWORD)

    private companion object {

        val NAME_FIELD = DocumentField(DocumentFields.NAME, DocumentFields.NAME, FieldKind.NORMALIZED_KEYWORD)
    }
}
