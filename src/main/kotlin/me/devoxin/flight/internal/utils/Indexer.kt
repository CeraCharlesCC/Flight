package me.devoxin.flight.internal.utils

import me.devoxin.flight.api.command.Cog
import me.devoxin.flight.api.util.ObjectStorage
import me.devoxin.flight.internal.entities.Jar
import org.reflections.Reflections
import org.reflections.scanners.Scanners
import org.reflections.util.ConfigurationBuilder
import org.reflections.util.FilterBuilder
import org.slf4j.LoggerFactory
import java.io.File
import java.lang.reflect.Modifier
import java.net.URLClassLoader

internal class Indexer {
    internal val jar: Jar?
    private val packageName: String
    private val reflections: Reflections
    internal val commandLoader by lazy { CogCommandLoader(jar) }

    constructor(packageName: String) {
        this.packageName = packageName
        this.jar = null
        reflections = Reflections(
            configuration(packageName).forPackage(packageName)
        )
    }

    constructor(packageName: String, jarPath: String) {
        this.packageName = packageName

        val commandJar = File(jarPath)
        check(commandJar.isFile) { "jarPath points to a non-existent file." }
        check(commandJar.extension == "jar") { "jarPath leads to a file which is not a jar." }

        val url = commandJar.toURI().toURL()
        val classLoader = URLClassLoader.newInstance(arrayOf(url), Cog::class.java.classLoader)
        this.jar = Jar(commandJar.nameWithoutExtension, commandJar.absolutePath, packageName, classLoader)
        try {
            reflections = Reflections(
                configuration(packageName).setUrls(url).addClassLoaders(classLoader)
            )
        } catch (t: Throwable) {
            try {
                jar.close()
            } catch (closeFailure: Throwable) {
                t.addSuppressed(closeFailure)
            }
            throw t
        }
    }

    fun getCogs(objectStorage: ObjectStorage): List<Cog> {
        check(jar?.isClosed != true) { "Command JAR is already closed." }
        val cogs = reflections.getSubTypesOf(Cog::class.java)
        log.debug("Discovered ${cogs.size} cogs in $packageName")

        val instances = mutableListOf<Cog>()
        try {
            cogs.filter { !Modifier.isAbstract(it.modifiers) && !it.isInterface && Cog::class.java.isAssignableFrom(it) }
                .forEach { instances += construct(it, objectStorage) }
            return instances
        } catch (t: Throwable) {
            // Construction can fail after earlier cogs were instantiated.
            for (cog in instances) {
                try {
                    cog.unload()
                } catch (cleanupFailure: Throwable) {
                    if (cleanupFailure !== t) t.addSuppressed(cleanupFailure)
                }
            }
            throw t
        }
    }

    private fun construct(cls: Class<out Cog>, objectStorage: ObjectStorage): Cog {
        return try {
            cls.getDeclaredConstructor(ObjectStorage::class.java).newInstance(objectStorage)
        } catch (t: NoSuchMethodException) {
            cls.getDeclaredConstructor().newInstance()
        }
    }

    companion object {
        private val log = LoggerFactory.getLogger(Indexer::class.java)

        private fun configuration(packageName: String) = ConfigurationBuilder()
            .setScanners(Scanners.SubTypes)
            .filterInputsBy(FilterBuilder().includePackage(packageName))
    }
}
