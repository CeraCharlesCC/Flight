package me.devoxin.flight.api

import me.devoxin.flight.api.annotations.Command
import me.devoxin.flight.api.command.Cog
import me.devoxin.flight.api.command.CommandRegistry
import me.devoxin.flight.api.context.MessageContext
import me.devoxin.flight.internal.utils.Indexer
import net.dv8tion.jda.api.Permission
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.jar.JarOutputStream
import java.util.jar.JarEntry
import javax.tools.ToolProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class CommandRegistryLifecycleTest {
    @Test
    fun `unloading one command preserves its cog until the final command is removed`() {
        val first = FirstLifecycleCog(null)
        val registry = CommandRegistry().apply { register(first) }
        val one = assertNotNull(registry.findMessageCommand("first"))
        val other = assertNotNull(registry.findMessageCommand("another_first"))
        val originalSnapshot = registry.values

        registry.unload(one)
        registry.unload(one)
        assertEquals(0, first.unloadCount)
        assertEquals(1, registry.size)
        assertNull(registry.findCommandByName("first"))
        assertSame(other, registry.findMessageCommand("another_first"))
        assertEquals(2, originalSnapshot.size)

        registry.unload(other)
        registry.unload(other)
        registry.unload(first)
        registry.clear()
        assertEquals(1, first.unloadCount)
        assertEquals(0, registry.size)
    }

    @Test
    fun `unloading a command that belongs to another registry is a no-op`() {
        val cog = FirstLifecycleCog(null)
        val registry = CommandRegistry()
        val foreignRegistry = CommandRegistry().apply { register(cog) }
        registry.unload(foreignRegistry.values.first())
        assertEquals(0, cog.unloadCount)
        assertEquals(2, foreignRegistry.size)
        foreignRegistry.clear()
        assertEquals(1, cog.unloadCount)
    }

    @Test
    fun `jar stays open while commands remain and closes after final command removal`() = withJarIndexer { indexer ->
        val jar = assertNotNull(indexer.jar)
        val registry = CommandRegistry()
        val first = FirstLifecycleCog(null)
        val second = SecondLifecycleCog(null)
        registry.register(first, indexer)
        registry.register(second, indexer)

        registry.unload(assertNotNull(registry.findMessageCommand("first")))
        assertEquals(0, first.unloadCount)
        assertFalse(jar.isClosed)
        registry.unload(first)
        assertEquals(1, first.unloadCount)
        assertFalse(jar.isClosed)
        registry.unload(assertNotNull(registry.findMessageCommand("second")))
        assertFalse(jar.isClosed)
        registry.unload(assertNotNull(registry.findMessageCommand("another_second")))
        assertEquals(1, second.unloadCount)
        assertTrue(jar.isClosed)
        assertEquals(0, registry.size)

        registry.unload(jar)
        registry.clear()
        assertEquals(1, second.unloadCount)
        assertFailsWith<IllegalStateException> { registry.register(FirstLifecycleCog(null), indexer) }
    }

    @Test
    fun `clear and jar unload close loaders and clean each cog exactly once`() = withJarIndexer { firstIndexer ->
        withJarIndexer { secondIndexer ->
            val firstJar = assertNotNull(firstIndexer.jar)
            val secondJar = assertNotNull(secondIndexer.jar)
            val registry = CommandRegistry()
            val first = FirstLifecycleCog(null)
            val second = SecondLifecycleCog(null)
            registry.register(first, firstIndexer)
            registry.register(second, secondIndexer)

            registry.unload(firstJar)
            registry.unload(firstJar)
            assertTrue(firstJar.isClosed)
            assertFalse(secondJar.isClosed)
            assertEquals(1, first.unloadCount)
            assertEquals(0, second.unloadCount)
            assertEquals(2, registry.size)

            registry.clear()
            assertTrue(secondJar.isClosed)
            assertEquals(1, second.unloadCount)
            assertEquals(0, registry.size)
        }
    }

    @Test
    fun `throwing unload hook cannot prevent other cogs and jars from being cleaned up`() = withJarIndexer { firstIndexer ->
        withJarIndexer { secondIndexer ->
            val registry = CommandRegistry()
            val firstJar = assertNotNull(firstIndexer.jar)
            val secondJar = assertNotNull(secondIndexer.jar)
            val first = ThrowingLifecycleCog()
            val second = SecondLifecycleCog(null)
            registry.register(first, firstIndexer)
            registry.register(second, secondIndexer)

            registry.clear()

            assertEquals(1, first.unloadCount)
            assertEquals(1, second.unloadCount)
            assertTrue(firstJar.isClosed)
            assertTrue(secondJar.isClosed)
            assertEquals(0, registry.size)
            assertNull(registry.findMessageCommand("throwing"))
            assertNull(registry.findMessageCommand("second"))
        }
    }

    @Test
    fun `failed registration closes an unused jar but not a registered one`() = withJarIndexer { firstIndexer ->
        withJarIndexer { secondIndexer ->
            val registry = CommandRegistry()
            val firstJar = assertNotNull(firstIndexer.jar)
            val secondJar = assertNotNull(secondIndexer.jar)
            registry.register(FirstLifecycleCog(null), firstIndexer)
            assertFailsWith<IllegalStateException> { registry.register(FirstLifecycleCog(null), firstIndexer) }
            assertFalse(firstJar.isClosed)
            assertFailsWith<IllegalStateException> { registry.register(FirstLifecycleCog(null), secondIndexer) }
            assertTrue(secondJar.isClosed)
            registry.clear()
        }
    }

    @Test
    fun `empty cog registration closes an unused jar`() = withJarIndexer { indexer ->
        val registry = CommandRegistry()
        registry.register(EmptyLifecycleCog(), indexer)
        assertEquals(0, registry.size)
        assertTrue(assertNotNull(indexer.jar).isClosed)
    }

    @Test
    fun `failed batch is not partially published`() {
        val registry = CommandRegistry().apply { register(FirstLifecycleCog(null)) }
        val originalSnapshot = registry.values
        assertFailsWith<IllegalStateException> {
            registry.register(SecondLifecycleCog(null), FirstLifecycleCog(null))
        }
        assertSame(originalSnapshot, registry.values)
        assertNull(registry.findMessageCommand("second"))
        assertEquals(2, registry.size)
    }

    @Test
    fun `lookups see old snapshot until the entire batch is ready`() {
        val registry = CommandRegistry()
        val staging = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val registration = executor.submit {
                val cogs = sequence {
                    yield(FirstLifecycleCog(null))
                    staging.countDown()
                    check(proceed.await(5, TimeUnit.SECONDS))
                    yield(SecondLifecycleCog(null))
                }.asIterable()
                registry.registerAll(cogs)
            }
            assertTrue(staging.await(5, TimeUnit.SECONDS))
            assertEquals(0, registry.size)
            assertTrue(registry.values.isEmpty())
            assertNull(registry.findMessageCommand("first"))
            proceed.countDown()
            registration.get(5, TimeUnit.SECONDS)
            assertEquals(4, registry.size)
            assertNotNull(registry.findMessageCommand("first"))
            assertNotNull(registry.findMessageCommand("second"))
        } finally {
            proceed.countDown()
            executor.shutdownNow()
            registry.clear()
        }
    }

    @Test
    fun `competing registrations cannot both claim the same trigger`() {
        val registry = CommandRegistry()
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val attempts = List(2) {
                executor.submit<Boolean> {
                    ready.countDown()
                    check(start.await(5, TimeUnit.SECONDS))
                    try {
                        registry.register(FirstLifecycleCog(null))
                        true
                    } catch (_: IllegalStateException) {
                        false
                    }
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            assertEquals(1, attempts.count { it.get(5, TimeUnit.SECONDS) })
            assertEquals(2, registry.size)
        } finally {
            start.countDown()
            executor.shutdownNow()
            registry.clear()
        }
    }

    @Test
    fun `public jar registration discovers an isolated class and closes its resource loader`() {
        val directory = Files.createTempDirectory("flight-jar-discovery-")
        val registry = CommandRegistry()
        val packageName = "flight.lifecycle.jarfixture"
        val className = "$packageName.IsolatedCog"
        val resource = "flight/lifecycle/jarfixture/fixture-resource.txt"
        try {
            val source = directory.resolve("IsolatedCog.java")
            Files.writeString(source, """
                package $packageName;
                import me.devoxin.flight.api.command.Cog;
                import me.devoxin.flight.api.annotations.Command;
                import me.devoxin.flight.api.context.MessageContext;
                public class IsolatedCog implements Cog {
                    public int unloadCount;
                    public boolean resourceAvailableDuringUnload;
                    @Command public void isolated(MessageContext ctx) {}
                    @Override public void unload() {
                        unloadCount++;
                        resourceAvailableDuringUnload = getClass().getClassLoader().getResource("$resource") != null;
                    }
                }
            """.trimIndent())
            val classpath = listOf(Cog::class.java, Unit::class.java, Permission::class.java)
                .map { File(it.protectionDomain.codeSource.location.toURI()).path }
                .distinct().joinToString(File.pathSeparator)
            val compiler = assertNotNull(ToolProvider.getSystemJavaCompiler())
            val diagnostics = ByteArrayOutputStream()
            val compileResult = compiler.run(null, diagnostics, diagnostics, "-parameters", "-classpath", classpath,
                "-d", directory.toString(), source.toString())
            assertEquals(0, compileResult, diagnostics.toString())
            val classEntry = className.replace('.', '/') + ".class"
            val jarFile = directory.resolve("fixture.jar")
            JarOutputStream(Files.newOutputStream(jarFile)).use { jar ->
                jar.putNextEntry(JarEntry(classEntry))
                Files.copy(directory.resolve(classEntry), jar)
                jar.closeEntry()
                jar.putNextEntry(JarEntry(resource))
                jar.write("fixture".toByteArray())
                jar.closeEntry()
            }
            assertFailsWith<ClassNotFoundException> { Class.forName(className) }
            registry.register(jarFile.toString(), packageName)
            val command = assertNotNull(registry.findMessageCommand("isolated"))
            val cogClass = command.cog.javaClass
            assertEquals(className, cogClass.name)
            assertEquals(1, registry.size)
            val loader = cogClass.classLoader
            assertTrue(loader !== Cog::class.java.classLoader)
            assertNotNull(loader.getResource(resource))
            val jar = assertNotNull(command.jar)
            assertFalse(jar.isClosed)

            registry.clear()

            assertEquals(1, cogClass.getField("unloadCount").getInt(command.cog))
            assertTrue(cogClass.getField("resourceAvailableDuringUnload").getBoolean(command.cog))
            assertTrue(jar.isClosed)
            assertNull(loader.getResource(resource))
            assertEquals(0, registry.size)
        } finally {
            registry.clear()
            directory.toFile().deleteRecursively()
        }
    }

    private fun withJarIndexer(test: (Indexer) -> Unit) {
        val jarFile = Files.createTempFile("flight-lifecycle-", ".jar")
        try {
            JarOutputStream(Files.newOutputStream(jarFile)).use { }
            val indexer = Indexer("flight.lifecycle.fixture", jarFile.toString())
            try {
                test(indexer)
            } finally {
                indexer.jar?.close()
            }
        } finally {
            Files.deleteIfExists(jarFile)
        }
    }

    @Test
    fun `clear unloads every cog instance once despite shared names and equality`() {
        for (name in listOf(null, "shared")) {
            val first = FirstLifecycleCog(name)
            val second = SecondLifecycleCog(name)
            assertTrue(first.equals(second), "The fixture must exercise identity rather than equality")
            val registry = CommandRegistry().apply { register(first, second) }

            assertEquals(4, registry.size)
            registry.clear()
            registry.clear()

            assertEquals(1, first.unloadCount)
            assertEquals(1, second.unloadCount)
            assertEquals(0, registry.size)
        }
    }

    @Test
    fun `unloading one cog preserves another instance that compares equal`() {
        val first = FirstLifecycleCog(null)
        val second = SecondLifecycleCog(null)
        val registry = CommandRegistry().apply { register(first, second) }

        assertEquals(2, registry.findCommandsByCog(first).size)
        registry.unload(first)

        assertEquals(1, first.unloadCount)
        assertEquals(0, second.unloadCount)
        assertEquals(2, registry.size)
        assertTrue(registry.values.all { it.cog === second })

        registry.clear()
        assertEquals(1, second.unloadCount)
    }
}

private abstract class LifecycleCog(private val displayName: String?) : Cog {
    var unloadCount = 0
    override fun name(): String? = displayName
    override fun unload() { unloadCount++ }
    override fun equals(other: Any?): Boolean = other is LifecycleCog
    override fun hashCode(): Int = 0
}

private class FirstLifecycleCog(name: String?) : LifecycleCog(name) {
    @Command fun first(ctx: MessageContext) = Unit
    @Command fun another_first(ctx: MessageContext) = Unit
}

private class SecondLifecycleCog(name: String?) : LifecycleCog(name) {
    @Command fun second(ctx: MessageContext) = Unit
    @Command fun another_second(ctx: MessageContext) = Unit
}

private class EmptyLifecycleCog : Cog

private class ThrowingLifecycleCog : LifecycleCog(null) {
    @Command fun throwing(ctx: MessageContext) = Unit
    override fun unload() {
        super.unload()
        error("Fixture cleanup failure")
    }
}
