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

import java.time.Duration
import java.time.Instant

/**
 * Executor of a single prepared query.
 */
internal fun interface QueryExecutor<T> {

    suspend fun execute(): T
}

/**
 * Calculator of the elapsed time of each result since the first one of the same series.
 */
internal class ElapsedTimeCalculator {

    private val firstInstants = mutableMapOf<String, Instant>()

    fun elapsed(seriesKey: String, instant: Instant): Duration =
        Duration.between(firstInstants.getOrPut(seriesKey) { instant }, instant)
}
