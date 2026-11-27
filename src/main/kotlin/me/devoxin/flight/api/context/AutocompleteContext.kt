package me.devoxin.flight.api.context

import me.devoxin.flight.api.CommandClient
import me.devoxin.flight.api.util.DSLMessageCreateBuilder
import me.devoxin.flight.internal.entities.Executable
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel
import net.dv8tion.jda.api.events.interaction.command.CommandAutoCompleteInteractionEvent
import net.dv8tion.jda.api.interactions.DiscordLocale
import net.dv8tion.jda.api.utils.FileUpload
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import java.util.concurrent.CompletableFuture

/** Slash-command access-check context for an autocomplete event, not a command invocation. */
class AutocompleteContext(
    override val commandClient: CommandClient,
    val event: CommandAutoCompleteInteractionEvent,
    override val invokedCommand: Executable
) : Context {
    override val contextType = ContextType.SLASH
    override val jda = event.jda
    override val author = event.user
    override val guild = event.guild
    override val member = event.member
    override val messageChannel: MessageChannel = event.channel as MessageChannel
    override val guildChannel: GuildMessageChannel? = event.takeIf { it.isFromGuild }?.guildChannel as? GuildMessageChannel
    override val isFromGuild = event.isFromGuild
    override val locale: DiscordLocale get() = event.userLocale
    override val guildLocale: DiscordLocale get() = event.guildLocale

    // Access checks must not turn a denied autocomplete into a regular message response.
    override fun think(ephemeral: Boolean): CompletableFuture<*> = unsupported()
    override fun respond(content: String): CompletableFuture<*> = unsupported()
    override fun respond(file: FileUpload): CompletableFuture<*> = unsupported()
    override fun respond(message: MessageCreateData): CompletableFuture<*> = unsupported()
    override fun respond(messageBuilder: DSLMessageCreateBuilder.() -> Unit): CompletableFuture<*> = unsupported()
    override fun send(content: String): Unit = unsupported()
    override fun sendPrivate(content: String): CompletableFuture<*> = unsupported()
    override fun sendPrivate(message: MessageCreateData): CompletableFuture<*> = unsupported()

    private fun unsupported(): Nothing = error("Autocomplete access checks cannot send message responses.")
}
