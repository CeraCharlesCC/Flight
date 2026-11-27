package me.devoxin.flight.api.command

import me.devoxin.flight.api.CommandFunction
import me.devoxin.flight.api.localization.CommandLocalizationProvider
import me.devoxin.flight.api.sync.CommandSyncScope
import me.devoxin.flight.api.util.ObjectStorage
import me.devoxin.flight.internal.parsers.Parser
import me.devoxin.flight.internal.entities.Jar
import me.devoxin.flight.internal.sync.CommandDataFactory
import me.devoxin.flight.internal.sync.CommandTargetBucketer
import me.devoxin.flight.internal.utils.CogCommandLoader
import me.devoxin.flight.internal.utils.Indexer
import net.dv8tion.jda.api.interactions.commands.Command as JdaCommand
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import org.slf4j.LoggerFactory
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Thread-safe command registry. Each lookup observes a complete immutable snapshot; mutations
 * (including batch registration and lifecycle callbacks) are serialized.
 *
 * Unloading removes commands from future lookups immediately. It does not cancel or wait for
 * commands that were already looked up, including autocomplete. Cog cleanup and JAR closure
 * happen synchronously, so callers must quiesce dispatch before unloading when in-flight work
 * needs cog resources or lazy class/resource loading from the JAR.
 * Lifecycle callbacks may read the registry, but must not attempt registry mutations or wait
 * for another thread to mutate the registry.
 */
class CommandRegistry(parsers: Map<Class<*>, Parser<*>> = emptyMap()) {
    private val parsers = HashMap(parsers)

    val objectStorage = ObjectStorage()

    private val cogCommandLoader = CogCommandLoader()
    private val mutationLock = Any()
    private var mutating = false

    @Volatile
    private var snapshot = RegistrySnapshot(emptyList(), emptyMap(), emptyMap(), emptyMap())

    val values: List<CommandFunction>
        get() = snapshot.commands

    val size: Int
        get() = snapshot.commands.size

    operator fun get(name: String): CommandFunction? {
        return findCommandByName(name)
    }

    fun containsKey(name: String): Boolean {
        return findCommandByName(name) != null
    }

    /**
     * Returns the globally scoped application commands as [CommandData].
     */
    fun toDiscordCommands(
        localizationProvider: CommandLocalizationProvider? = null
    ): List<CommandData> {
        return toDiscordCommandTargets(localizationProvider)
            .firstOrNull { it.scope == CommandSyncScope.Global }
            ?.commands
            .orEmpty()
    }

    /**
     * Returns the registered application commands grouped by their natural deployment scope.
     */
    fun toDiscordCommandTargets(
        localizationProvider: CommandLocalizationProvider? = null
    ): List<DiscordCommandTarget> {
        return CommandTargetBucketer.bucket(snapshot.commands).mapNotNull { bucket ->
            val payload = bucket.commands.asSequence()
                .filter(CommandFunction::isApplicationCommand)
                .map { toCommandData(it, localizationProvider) }
                .toList()

            payload.takeIf { it.isNotEmpty() }
                ?.let { DiscordCommandTarget(bucket.scope, it) }
        }
    }

    fun toCommandData(
        command: CommandFunction,
        localizationProvider: CommandLocalizationProvider? = null
    ): CommandData {
        return CommandDataFactory.createCommandData(command, localizationProvider)
    }

    fun clear() = mutate {
        removeCommands { true }
    }

    fun findCommandByName(name: String): CommandFunction? {
        val matches = snapshot.commandsByName[name.lowercase()].orEmpty()
        return matches.firstOrNull(CommandFunction::isPrefixCapable)
            ?: matches.firstOrNull { it.isSlashCapable }
            ?: matches.firstOrNull()
    }

    fun findCommandByAlias(alias: String): CommandFunction? {
        val normalized = alias.lowercase()
        return snapshot.messageTriggers[normalized]?.takeIf { normalized in it.properties.aliases }
    }

    fun findMessageCommand(trigger: String): CommandFunction? {
        return snapshot.messageTriggers[trigger.lowercase()]
    }

    fun findApplicationCommand(name: String, type: JdaCommand.Type): CommandFunction? {
        return snapshot.applicationCommands[ApplicationCommandKey.of(name, type)]
    }

    fun findSlashCommand(name: String): CommandFunction? {
        return findApplicationCommand(name, JdaCommand.Type.SLASH)
    }

    fun findUserCommand(name: String): CommandFunction? {
        return findApplicationCommand(name, JdaCommand.Type.USER)
    }

    fun findMessageContextCommand(name: String): CommandFunction? {
        return findApplicationCommand(name, JdaCommand.Type.MESSAGE)
    }

    fun findCogByName(name: String): Cog? {
        return snapshot.commands.firstOrNull { it.cog.name() == name || it.cog::class.simpleName == name }?.cog
    }

    fun findCommandsByCog(cog: Cog): List<CommandFunction> {
        return snapshot.commands.filter { it.cog === cog }
    }

    fun unload(commandFunction: CommandFunction) = mutate {
        removeCommands { it === commandFunction }
    }

    fun unload(cog: Cog) = mutate {
        removeCommands { it.cog === cog }
    }

    fun unload(jar: Jar) = mutate {
        removeCommands { it.jar === jar }
    }

    fun register(packageName: String) = mutate {
        registerDiscovered(Indexer(packageName))
    }

    fun register(jarPath: String, packageName: String) = mutate {
        registerDiscovered(Indexer(packageName, jarPath))
    }

    fun register(vararg cogs: Cog) {
        registerAll(cogs.asList())
    }

    fun registerAll(cogs: Iterable<Cog>) = mutate {
        registerAtomically(cogs, cogCommandLoader)
    }

    fun register(cog: Cog) = registerAll(listOf(cog))

    internal fun register(cog: Cog, indexer: Indexer) = mutate {
        try {
            registerAtomically(listOf(cog), indexer.commandLoader)
        } finally {
            indexer.jar?.let(::closeIfUnused)
        }
    }

    private fun registerDiscovered(indexer: Indexer) {
        var cogs = emptyList<Cog>()
        try {
            cogs = indexer.getCogs(objectStorage)
            registerAtomically(cogs, indexer.commandLoader)
        } finally {
            // Discovered instances are registry-owned; dispose any that did not get registered.
            try {
                cogs.filter { cog -> snapshot.commands.none { it.cog === cog } }.forEach(::doUnload)
            } finally {
                indexer.jar?.let(::closeIfUnused)
            }
        }
    }

    private fun registerAtomically(cogs: Iterable<Cog>, loader: CogCommandLoader) {
        val current = snapshot
        val stagedCommands = current.commands.toMutableList()
        val stagedMessageTriggers = LinkedHashMap(current.messageTriggers)
        val stagedApplicationCommands = LinkedHashMap(current.applicationCommands)

        for (cog in cogs) {
            try {
                for (command in loader.loadCommands(cog)) {
                    validateRegistration(command, stagedMessageTriggers, stagedApplicationCommands)
                    stageIndexes(command, stagedMessageTriggers, stagedApplicationCommands)
                    stagedCommands += command
                }
            } catch (t: Throwable) {
                throw wrapCogRegistrationFailure(cog, t)
            }
        }

        snapshot = RegistrySnapshot(
            Collections.unmodifiableList(stagedCommands),
            stagedCommands.groupBy(CommandFunction::normalizedName),
            stagedMessageTriggers,
            stagedApplicationCommands
        )
    }

    private fun validateRegistration(
        command: CommandFunction,
        stagedMessageTriggers: Map<String, CommandFunction>,
        stagedApplicationCommands: Map<ApplicationCommandKey, CommandFunction>
    ) {
        if (command.isPrefixCapable) {
            for (argument in command.arguments) {
                if (argument.type == net.dv8tion.jda.api.entities.Invite::class.java &&
                    argument.type !in parsers
                ) {
                    throw IllegalStateException(
                        "Cannot register message command '${command.name}': ${argument.type.name} has no default parser. " +
                            "Use me.devoxin.flight.api.arguments.types.Invite and resolve it explicitly, " +
                            "or register a custom parser returning a JDA Invite before registering the command."
                    )
                }
            }

            val triggers = linkedSetOf(command.normalizedName)
            triggers += command.properties.aliases

            for (trigger in triggers) {
                val existing = stagedMessageTriggers[trigger]

                if (existing != null) {
                    throw RuntimeException(
                        "Cannot register command ${command.name} because the message trigger '$trigger' is already registered to ${existing.name}."
                    )
                }
            }
        }

        command.applicationCommandType?.let { type ->
            val key = ApplicationCommandKey.of(command.name, type)
            val existing = stagedApplicationCommands[key]

            if (existing != null) {
                throw RuntimeException(
                    "Cannot register command ${command.name} because the ${type.name.lowercase()} application command name is already registered."
                )
            }

            try {
                CommandDataFactory.createCommandData(command, null)
            } catch (t: Throwable) {
                throw IllegalStateException(
                    "Failed to register application command '${command.name}': ${t.message}",
                    t
                )
            }
        }
    }

    private fun stageIndexes(
        command: CommandFunction,
        stagedMessageTriggers: MutableMap<String, CommandFunction>,
        stagedApplicationCommands: MutableMap<ApplicationCommandKey, CommandFunction>
    ) {
        if (command.isPrefixCapable) {
            stagedMessageTriggers[command.normalizedName] = command

            for (alias in command.properties.aliases) {
                stagedMessageTriggers[alias] = command
            }
        }

        command.applicationCommandType?.let { type ->
            stagedApplicationCommands[ApplicationCommandKey.of(command.name, type)] = command
        }
    }

    private fun wrapCogRegistrationFailure(cog: Cog, throwable: Throwable): IllegalStateException {
        val cause = throwable.cause ?: throwable

        return IllegalStateException(
            "Failed to register cog ${describeCog(cog)}: ${cause.message ?: cause::class.simpleName}",
            throwable
        )
    }

    private fun describeCog(cog: Cog): String {
        val className = cog::class.qualifiedName ?: cog::class.simpleName ?: "UnknownCog"
        return "$className ($cog)"
    }

    private fun removeCommands(predicate: (CommandFunction) -> Boolean) {
        val (removed, remaining) = snapshot.commands.partition(predicate)
        if (removed.isEmpty()) return

        val messageTriggers = linkedMapOf<String, CommandFunction>()
        val applicationCommands = linkedMapOf<ApplicationCommandKey, CommandFunction>()
        remaining.forEach { stageIndexes(it, messageTriggers, applicationCommands) }

        // Publish removal before running user callbacks. Lookups never see partial indexes.
        snapshot = RegistrySnapshot(
            Collections.unmodifiableList(remaining),
            remaining.groupBy(CommandFunction::normalizedName),
            messageTriggers,
            applicationCommands
        )

        val unloadedCogs = Collections.newSetFromMap(IdentityHashMap<Cog, Boolean>())
        for (command in removed) {
            val cog = command.cog
            if (unloadedCogs.add(cog) && remaining.none { it.cog === cog }) {
                doUnload(cog)
            }
        }

        removed.mapNotNull(CommandFunction::jar).distinct().forEach(::closeIfUnused)
    }

    private fun closeIfUnused(jar: Jar) {
        if (snapshot.commands.none { it.jar === jar }) {
            try {
                jar.close()
            } catch (t: Throwable) {
                log.error("An error occurred whilst closing command JAR {}", jar.location, t)
            }
        }
    }

    private fun doUnload(cog: Cog) {
        try {
            cog.unload()
        } catch (t: Throwable) {
            log.error("An error occurred whilst unloading cog {}", cog::class.java.name, t)
        }
    }

    private inline fun <T> mutate(block: () -> T): T = synchronized(mutationLock) {
        check(!mutating) { "Reentrant command registry mutation is not supported." }
        mutating = true
        try {
            block()
        } finally {
            mutating = false
        }
    }

    private data class RegistrySnapshot(
        val commands: List<CommandFunction>,
        val commandsByName: Map<String, List<CommandFunction>>,
        val messageTriggers: Map<String, CommandFunction>,
        val applicationCommands: Map<ApplicationCommandKey, CommandFunction>
    )

    companion object {
        private val log = LoggerFactory.getLogger(CommandRegistry::class.java)
    }
}
