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

package io.qalipsis.plugins.influxdb

import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.jupiter.api.Test

internal class InfluxDbStepConnectionImplTest {

    @Test
    fun `given the gzip enabled when creating a client then the client compresses the requests`() {
        // given
        val connection = InfluxDbStepConnectionImpl().apply {
            basic("user", "password")
            enableGzip()
        }

        // when
        val client = connection.createClient()

        // then
        assertThat(client.isGzipEnabled()).isTrue()
        client.close()
    }

    @Test
    fun `given the gzip not enabled when creating a client then the client does not compress the requests`() {
        // when
        val client = InfluxDbStepConnectionImpl().apply { basic("user", "password") }.createClient()

        // then
        assertThat(client.isGzipEnabled()).isFalse()
        client.close()
    }
}
