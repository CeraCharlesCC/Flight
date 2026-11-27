package me.devoxin.flight.api.hooks

import me.devoxin.flight.api.CommandFunction
import me.devoxin.flight.api.check.CheckType
import me.devoxin.flight.api.context.Context
import me.devoxin.flight.api.exceptions.BadArgument
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.events.interaction.command.CommandAutoCompleteInteractionEvent
import net.dv8tion.jda.api.events.message.MessageReceivedEvent

interface CommandEventAdapter {
    /**
     * Invoked when a pre-execution check fails.
     */
    fun onCheckFailed(ctx: Context, command: CommandFunction, checkType: CheckType)

    /**
     * Invoked when an invalid argument is passed.
     */
    fun onBadArgument(ctx: Context, command: CommandFunction, error: BadArgument)

    /**
     * Invoked when the parser encounters an internal error.
     */
    fun onParseError(ctx: Context, command: CommandFunction, error: Throwable)

    /**
     * Invoked when an internal error occurs within Flight
     */
    fun onInternalError(error: Throwable)

    /**
     * Invoked when a command was not found for the input provided by the user.
     * This will only be triggered upon successful prefix match, but unsuccessful command label match.
     *
     * @param ctx
     *        The command context.
     * @param command
     *        The command label that the user provided.
     * @param args
     *        Any additional arguments provided by the user.
     */
    fun onUnknownCommand(event: MessageReceivedEvent, command: String, args: List<String>)

    /**
     * Shared authorization check for invocation and autocomplete. Keep this side-effect free;
     * autocomplete receives an AutocompleteContext and a denial returns empty choices.
     */
    fun onCommandAccessCheck(ctx: Context, command: CommandFunction): Boolean = true

    /**
     * Invoked before a command is executed, after access checks. Never called for autocomplete.
     * Use [onCommandAccessCheck] for authorization rather than invocation-specific hooks.
     *
     * @return True, if the command should still be executed
     */
    fun onCommandPreInvoke(ctx: Context, command: CommandFunction): Boolean

    /**
     * Invoked after a command has executed, regardless of whether the command execution encountered an error
     *
     * @param ctx
     *        The command context.
     * @param command
     *        The command that finished processing.
     * @param failed
     *        Whether the command encountered an error or not. You can use `onCommandError` to retrieve the error.
     */
    fun onCommandPostInvoke(ctx: Context, command: CommandFunction, failed: Boolean)

    /**
     * Invoked when a command encounters an error during execution.
        *
        * Implementations may receive typed execution failures such as
        * [me.devoxin.flight.api.exceptions.CommandTimeoutException],
        * [me.devoxin.flight.api.exceptions.CommandCancelledException], and
        * [me.devoxin.flight.api.exceptions.CommandInvocationException].
     */
    fun onCommandError(ctx: Context, command: CommandFunction, error: Throwable)

    /**
     * Invoked when a command is executed while on cool-down.
     *
     * @param ctx
     *        The command context.
     * @param command
     *        The command that encountered the cool-down.
     * @param cooldown
     *        The remaining time of the cool-down, in milliseconds.
     */
    fun onCommandCooldown(ctx: Context, command: CommandFunction, cooldown: Long)

    /**
     * Invoked when an autocomplete handler encounters an error during execution.
        *
        * Implementations may receive typed execution failures such as
        * [me.devoxin.flight.api.exceptions.AutocompleteTimeoutException],
        * [me.devoxin.flight.api.exceptions.AutocompleteCancelledException], and
        * [me.devoxin.flight.api.exceptions.AutocompleteInvocationException].
     */
    fun onAutocompleteError(event: CommandAutoCompleteInteractionEvent, error: Throwable)

    /**
     * Invoked when a user lacks permissions to execute a command
     */
    fun onUserMissingPermissions(ctx: Context, command: CommandFunction, permissions: List<Permission>)

    /**
     * Invoked when the bot lacks permissions to execute a command
     */
    fun onBotMissingPermissions(ctx: Context, command: CommandFunction, permissions: List<Permission>)
}
