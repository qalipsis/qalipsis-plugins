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

package io.qalipsis.plugins.graphite.client.codecs

import assertk.assertThat
import assertk.assertions.isEqualTo
import io.mockk.mockk
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelHandlerContext
import io.qalipsis.plugins.graphite.client.GraphiteRecord
import org.junit.jupiter.api.Test
import java.time.Instant

internal class PlaintextEncoderTest {

    @Test
    internal fun `given a record with tags refused by Graphite when encoding then the tags are sanitized or ignored`() {
        val out = Unpooled.buffer()
        val record = GraphiteRecord(
            "Qalipsis.My Event", Instant.ofEpochSecond(1234), 12.5,
            mapOf("Kind" to "~A;B", "step" to "", "zone" to "FR")
        )

        PlaintextEncoder().encode(mockk<ChannelHandlerContext>(relaxed = true), listOf(record), out)

        assertThat(out.toString(Charsets.UTF_8)).isEqualTo("qalipsis.my-event;kind=_a_b;zone=fr 12.5 1234\n")
    }
}
