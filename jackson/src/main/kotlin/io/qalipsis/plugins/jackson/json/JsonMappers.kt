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

package io.qalipsis.plugins.jackson.json

import tools.jackson.databind.cfg.DateTimeFeature
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

/**
 * Creates a [JsonMapper] with the module for Kotlin registered, then applies [configuration] on its builder.
 */
internal fun createJsonMapper(configuration: JsonMapper.Builder.() -> Unit): JsonMapper =
    JsonMapper.builder()
        .addModule(KotlinModule.Builder().build())
        // Default of Jackson 2, kept for compatibility.
        .enable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
        .apply(configuration)
        .build()
