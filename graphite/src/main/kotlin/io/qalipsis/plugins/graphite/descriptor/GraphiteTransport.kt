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
package io.qalipsis.plugins.graphite.descriptor

import io.netty.channel.EventLoopGroup
import io.netty.channel.epoll.EpollEventLoopGroup
import io.netty.channel.epoll.EpollSocketChannel
import io.netty.channel.kqueue.KQueueEventLoopGroup
import io.netty.channel.kqueue.KQueueSocketChannel
import io.netty.channel.nio.NioEventLoopGroup
import io.netty.channel.socket.SocketChannel
import io.netty.channel.socket.nio.NioSocketChannel
import kotlin.reflect.KClass

/**
 * Closed set of the Netty transports that the declarative scenarios can select for the connection of the steps saving
 * data into Graphite, written in lower or upper case: `nio` (portable, the default), `epoll` (Linux) and `kqueue`
 * (macOS and BSD). A native transport is only available on its platform.
 *
 * @property channelClass type of the channel of the connection
 * @property workerGroup creates the group of threads of the connection, matching the channel
 */
@Suppress("DEPRECATION")
internal enum class GraphiteTransport(
    val channelClass: KClass<out SocketChannel>,
    val workerGroup: () -> EventLoopGroup
) {
    NIO(NioSocketChannel::class, { NioEventLoopGroup() }),
    EPOLL(EpollSocketChannel::class, { EpollEventLoopGroup() }),
    KQUEUE(KQueueSocketChannel::class, { KQueueEventLoopGroup() })
}
