package me.devoxin.flight.internal.events

import net.dv8tion.jda.api.events.Event
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Client-owned event subscriptions. User predicates and future callbacks never run under the registry lock. */
internal class EventWaiter {
    private val lock = Any()
    private val pending = mutableMapOf<Class<out Event>, MutableSet<Subscription<*>>>()
    private val scheduler = ScheduledThreadPoolExecutor(1).apply {
        removeOnCancelPolicy = true
        executeExistingDelayedTasksAfterShutdownPolicy = false
    }
    private var closed = false

    internal val pendingCount: Int
        get() = synchronized(lock) { pending.values.sumOf { it.size } }
    internal val scheduledCount: Int
        get() = scheduler.queue.size

    fun <T : Event> waitFor(type: Class<T>, predicate: (T) -> Boolean, timeout: Long): CompletableFuture<T> {
        val subscription = Subscription(type, predicate)
        val future = subscription.future
        future.whenComplete { _, _ ->
            synchronized(lock) {
                pending[type]?.let { subscriptions ->
                    subscriptions.remove(subscription)
                    if (subscriptions.isEmpty()) pending.remove(type)
                }
                subscription.timeoutTask?.cancel(false)
            }
        }
        synchronized(lock) {
            if (closed) return CompletableFuture.failedFuture(IllegalStateException("Event waiter is shut down."))
            pending.getOrPut(type) { mutableSetOf() }.add(subscription)
            if (timeout > 0) {
                subscription.timeoutTask = scheduler.schedule(
                    { future.completeExceptionally(TimeoutException()) },
                    timeout, TimeUnit.MILLISECONDS
                )
            }
        }
        return future
    }

    fun dispatch(event: Event) {
        val subscriptions = synchronized(lock) {
            pending.filterKeys { it.isInstance(event) }.values.flatten()
        }
        subscriptions.forEach { it.tryAccept(event) }
    }

    fun shutdown() {
        val subscriptions = synchronized(lock) {
            if (closed) return
            closed = true
            pending.values.flatten().also {
                pending.clear()
                scheduler.shutdownNow()
            }
        }
        subscriptions.forEach { it.future.cancel(false) }
    }

    private class Subscription<T : Event>(val type: Class<T>, val predicate: (T) -> Boolean) {
        val future = CompletableFuture<T>()
        var timeoutTask: ScheduledFuture<*>? = null

        fun tryAccept(event: Event) {
            if (future.isDone) return
            val typed = type.cast(event)
            try {
                if (predicate(typed)) future.complete(typed)
            } catch (error: Throwable) {
                future.completeExceptionally(error)
            }
        }
    }
}
