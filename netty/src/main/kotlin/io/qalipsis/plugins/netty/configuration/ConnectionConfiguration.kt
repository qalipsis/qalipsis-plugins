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

package io.qalipsis.plugins.netty.configuration

import io.netty.channel.ChannelOption
import io.qalipsis.api.annotations.Spec
import io.qalipsis.api.constraints.PositiveDuration
import java.net.InetAddress
import java.time.Duration
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Positive

/**
 *
 * @property readTimeout timeout duration to receive a response after a request
 * @property shutdownTimeout timeout duration to close an open connection
 * @property sendBufferSize size (in bytes) of the sending buffer, defaults to OS auto-tuned value when null
 * @property receiveBufferSize size (in bytes) of the receiving buffer, defaults to OS auto-tuned value when null
 * @property nettyChannelOptions additional netty options to overload the default
 */
@Spec
class ConnectionConfiguration internal constructor(
    @field:PositiveDuration var readTimeout: Duration = Duration.ofSeconds(10),
    @field:PositiveDuration var shutdownTimeout: Duration = Duration.ofSeconds(10),
    var sendBufferSize: Int? = null,
    var receiveBufferSize: Int? = null,
    internal var nettyChannelOptions: MutableMap<ChannelOption<*>, Any> = mutableMapOf()
) {

    // Address given explicitly, otherwise the host name is resolved when the step connects.
    private var explicitAddress: InetAddress? = null

    /**
     * Address of the remote host. Its name is only resolved when the step connects, so that a scenario can be built and
     * validated where the host is unknown.
     */
    internal val inetAddress: InetAddress
        get() = explicitAddress ?: InetAddress.getByName(host)

    @field:NotBlank
    internal var host: String = "localhost"

    @field:NotNull
    @field:Positive
    internal var port: Int = 0

    /**
     * Configures the remote host and port to send the requests.
     */
    fun address(host: String, port: Int) {
        this.explicitAddress = null
        this.host = host
        this.port = port
    }

    /**
     * Configures the remote address and port to send the requests.
     */
    fun address(address: InetAddress, port: Int) {
        this.explicitAddress = address
        this.host = address.hostAddress
        this.port = port
    }

    /**
     * Configures an additional option to apply to the Netty channel.
     */
    fun <T : Any> nettyChannelOption(key: ChannelOption<T>, value: T) {
        nettyChannelOptions[key] = value
    }

    /**
     * Configures additional options to apply to the Netty channel.
     */
    fun nettyChannelOptions(vararg options: Pair<ChannelOption<*>, Any>) {
        nettyChannelOptions.putAll(options)
    }
}
