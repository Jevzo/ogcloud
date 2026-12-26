package io.ogwars.cloud.livestate

import io.netty.channel.ChannelDuplexHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelPromise
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Closes a connection on which nothing came back for [limit] after a write. A machine that lost its power closes none, and
 * Linux gives up only after about 15 minutes; closed, Lettuce connects again and asks Sentinel where the primary is now.
 */
internal class SilenceTimeout(
    private val limit: Duration,
) : ChannelDuplexHandler() {
    private val log = LoggerFactory.getLogger(javaClass)

    // Netty calls a channel's handlers on one thread.
    private var timeout: Future<*>? = null

    override fun write(
        ctx: ChannelHandlerContext,
        message: Any,
        promise: ChannelPromise,
    ) {
        if (timeout == null) {
            timeout = ctx.executor().schedule({ giveUp(ctx) }, limit.toMillis(), TimeUnit.MILLISECONDS)
        }
        ctx.write(message, promise)
    }

    override fun channelRead(
        ctx: ChannelHandlerContext,
        message: Any,
    ) {
        answered()
        ctx.fireChannelRead(message)
    }

    override fun channelInactive(ctx: ChannelHandlerContext) {
        answered()
        ctx.fireChannelInactive()
    }

    private fun answered() {
        timeout?.cancel(false)
        timeout = null
    }

    private fun giveUp(ctx: ChannelHandlerContext) {
        log.warn("{} did not answer for {}; connecting again", ctx.channel().remoteAddress(), limit)
        ctx.close()
    }
}
