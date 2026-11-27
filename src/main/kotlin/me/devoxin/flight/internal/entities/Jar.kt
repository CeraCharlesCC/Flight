package me.devoxin.flight.internal.entities

import java.net.URLClassLoader
import java.util.concurrent.atomic.AtomicBoolean

class Jar(
    val name: String,
    val location: String,
    val packageName: String,
    private val classLoader: URLClassLoader
) {

    private val closed = AtomicBoolean(false)
    internal val isClosed: Boolean
        get() = closed.get()

    internal fun close() {
        if (closed.compareAndSet(false, true)) classLoader.close()
    }

}
