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

import com.fasterxml.jackson.databind.json.JsonMapper
import com.fasterxml.jackson.datatype.jdk8.Jdk8Module
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.KotlinModule
import io.micronaut.jackson.modules.BeanIntrospectionModule

/**
 * Creates a [JsonMapper] with the modules for Kotlin, Java time, JDK8 and Micronaut bean introspection registered,
 * then applies [configuration] on its builder.
 */
internal fun createJsonMapper(configuration: JsonMapper.Builder.() -> Unit): JsonMapper =
    JsonMapper.builder()
        .addModule(BeanIntrospectionModule())
        .addModule(JavaTimeModule())
        .addModule(KotlinModule.Builder().build())
        .addModule(Jdk8Module())
        .apply(configuration)
        .build()
