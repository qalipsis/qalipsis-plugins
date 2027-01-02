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


package io.qalipsis.plugins.image

import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isNotEmpty
import io.qalipsis.runtime.nativeimage.NativeMetadata
import org.junit.jupiter.api.Test

/**
 * Verifies that the results of the steps, which the scenarios can convert to JSON, are registered for the reflection in
 * the native executables: a missing one only fails when it is used.
 */
internal class NativeMetadataTest {

    @Test
    internal fun `given the introspected classes of the plugins when reading the native metadata then they are all registered`() {
        // given
        val classes = NativeMetadata.introspectedTypes("io.qalipsis.plugins")

        // when
        val registeredTypes = NativeMetadata.registeredTypes(*PLUGINS)

        // then
        assertThat(classes).isNotEmpty()
        assertThat(classes.filterNot { it in registeredTypes }).isEmpty()
    }

    private companion object {

        val PLUGINS = listOf(
            "cassandra", "elasticsearch", "graphite", "influxdb", "jakarta-ee-messaging", "jms", "kafka",
            "mongodb", "netty", "rabbitmq", "redis-lettuce", "slack", "sql", "timescaledb"
        ).map { "io.qalipsis.plugin/qalipsis-plugin-$it" }.toTypedArray()
    }
}
