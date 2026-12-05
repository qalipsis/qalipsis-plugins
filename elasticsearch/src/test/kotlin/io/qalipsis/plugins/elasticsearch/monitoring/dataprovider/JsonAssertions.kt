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

import assertk.Assert
import assertk.assertions.isEqualTo
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper

private val testMapper = ObjectMapper()

/**
 * Parses a JSON string, the result can be compared to the parsed form of a built [JsonNode].
 */
internal fun json(value: String): JsonNode = testMapper.readTree(value)

/**
 * Compares the JSON representation, independently of the numeric types used to build the node.
 */
internal fun Assert<JsonNode?>.isJsonEqualTo(expected: String) =
    transform { testMapper.readTree(it.toString()) }.isEqualTo(json(expected))
