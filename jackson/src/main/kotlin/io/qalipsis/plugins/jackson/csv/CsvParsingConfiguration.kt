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

package io.qalipsis.plugins.jackson.csv

import io.qalipsis.api.annotations.Spec
import jakarta.validation.constraints.NotEmpty

/**
 * Configuration to parse data from a CSV file.
 *
 * @author Eric Jessé
 */
@Spec
internal data class CsvParsingConfiguration internal constructor(
    var lineSeparator: @NotEmpty String = System.lineSeparator(),
    var columnSeparator: Char = ',',
    var escapeChar: Char = '\\',
    var quoteChar: Char = '"',
    var allowComments: Boolean = false
)
