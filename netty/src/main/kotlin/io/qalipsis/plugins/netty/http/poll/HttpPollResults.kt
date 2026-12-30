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

package io.qalipsis.plugins.netty.http.poll

import io.micronaut.core.annotation.Introspected
import java.time.Duration
import java.time.Instant

/**
 * Records received by one execution of a `httpPoll` step, with the meters of the call.
 *
 * @property records records extracted from the body of the response, in their order
 * @property meters meters of the call
 *
 * @author Eric Jessé
 */
@Introspected
class HttpPollResults<R>(
    val records: List<HttpPollRecord<R>>,
    val meters: HttpPollMeters
) : Iterable<HttpPollRecord<R>> {

    override fun iterator(): Iterator<HttpPollRecord<R>> = records.iterator()
}

/**
 * Record extracted from the body of a response received by a `httpPoll` step.
 *
 * @property value value of the record
 * @property index position of the record in the response, starting at 0
 * @property receivedAt instant when the response was received
 * @property status code of the HTTP status of the response
 * @property headers headers of the response, by lower-case name
 *
 * @author Eric Jessé
 */
@Introspected
data class HttpPollRecord<R>(
    val value: R,
    val index: Int,
    val receivedAt: Instant,
    val status: Int,
    val headers: Map<String, String>
)

/**
 * Meters of one execution of a `httpPoll` step.
 *
 * @property fetchedRecords count of records extracted from the response
 * @property timeToResult duration from the start of the call to the reception of the complete response
 * @property receivedBytes size of the body of the response, in bytes
 *
 * @author Eric Jessé
 */
@Introspected
data class HttpPollMeters(
    val fetchedRecords: Int,
    val timeToResult: Duration,
    val receivedBytes: Int
)
