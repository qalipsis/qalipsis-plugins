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

import io.netty.handler.codec.http.HttpMethod
import io.qalipsis.api.annotations.Scenario
import io.qalipsis.api.executionprofile.regular
import io.qalipsis.api.lang.concurrentList
import io.qalipsis.api.scenario.scenario
import io.qalipsis.api.steps.map
import io.qalipsis.api.steps.onEach
import io.qalipsis.plugins.netty.http.request.SimpleHttpRequest
import io.qalipsis.plugins.netty.netty
import java.time.Duration

/**
 * Polls the test HTTP server, which describes the received requests: each request carries the value received by the
 * former poll plus one.
 */
object HttpPollScenario {

    const val minions = 3

    var httpPort = 0

    val receivedValues = concurrentList<Int>()

    @Scenario("netty-http-poll")
    fun pollScenario() {
        scenario {
            minionsCount = minions
            profile {
                regular(100, minionsCount)
            }
        }
            .start()
            .netty()
            .httpPoll {
                name = "poll"
                connect { url("http://localhost:$httpPort") }
                pollDelay(Duration.ofMillis(100))
            }
            .deserialize(Map::class)
            .apply {
                request { last ->
                    val after = last?.value?.let(::afterOf)?.plus(1) ?: 0
                    SimpleHttpRequest(HttpMethod.GET, "/poll").addParameter("after", "$after")
                }
            }
            .flatten()
            .map { afterOf(it.value) }
            .onEach { receivedValues += it }
    }

    private fun afterOf(body: Map<*, *>): Int =
        ((body["parameters"] as Map<*, *>)["after"] as List<*>).single().toString().toInt()
}
