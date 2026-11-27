package me.devoxin.flight.api.command

import me.devoxin.flight.api.CommandFunction
import me.devoxin.flight.api.context.Context

interface Cog {

    fun name(): String? = null

    /**
     * Invoked when an error occurs during command execution.
     * This is local to the cog, allowing for per-cog error handling.
        *
        * Implementations may receive typed execution failures such as
        * [me.devoxin.flight.api.exceptions.CommandTimeoutException],
        * [me.devoxin.flight.api.exceptions.CommandCancelledException], and
        * [me.devoxin.flight.api.exceptions.CommandInvocationException].
     *
     * @return Whether the error was handled or not. If it wasn't,
     *         the error will be passed back to the registered
     *         CommandClientAdapter for handling.
     */
    fun onCommandError(ctx: Context, command: CommandFunction, error: Throwable): Boolean = false

    /**
     * Invoked for both command execution and autocomplete. This access check is local to
     * all commands inside the cog. Keep it side-effect free; autocomplete receives an
     * [me.devoxin.flight.api.context.AutocompleteContext] and denial returns empty choices.
     *
        * Returning `false` prevents execution and surfaces a
        * [me.devoxin.flight.api.check.CheckType.LOCAL_CHECK] failure through the
        * centralized command failure pipeline.
        *
        * @return Whether the command execution should continue or not.
     */
    fun localCheck(ctx: Context, command: CommandFunction): Boolean = true

    /**
     * Invoked once when the final registered command belonging to this cog instance is removed
     * from its [CommandRegistry]. Framework-discovered cogs that cannot be registered are also
     * cleaned up. This can be used to release resources.
     *
     * This hook runs synchronously and does not wait for in-flight commands. See [CommandRegistry]
     * for the unloading and concurrency contract.
     */
    fun unload(): Unit = Unit
}
