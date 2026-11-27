package me.devoxin.flight.internal.execution

import me.devoxin.flight.api.CommandFunction
import me.devoxin.flight.api.SubCommandFunction
import me.devoxin.flight.api.check.CheckType
import me.devoxin.flight.api.context.Context
import me.devoxin.flight.api.error.CommandFailure
import me.devoxin.flight.api.hooks.CommandEventAdapter
import net.dv8tion.jda.api.entities.channel.middleman.StandardGuildMessageChannel

/** Evaluates access without replying or invoking execution hooks. */
internal class CommandAccessChecks(
    private val ownerIds: Set<Long>,
    private val listeners: List<CommandEventAdapter>
) {
    fun check(ctx: Context, cmd: CommandFunction): CommandFailure.UserFacing? {
        val props = cmd.properties
        val subcommand = ctx.invokedCommand as? SubCommandFunction
        val requiresGuildContext = props.requiresGuildContext || subcommand?.properties?.guildOnly == true

        fun failure(type: CheckType) = CommandFailure.CheckFailure(ctx, cmd, type)

        if (!cmd.supportsContext(ctx.contextType)) return failure(CheckType.EXECUTION_CONTEXT)
        if (props.developerOnly && ctx.author.idLong !in ownerIds) return failure(CheckType.DEVELOPER_CHECK)
        if (!ctx.isFromGuild && requiresGuildContext) return failure(CheckType.GUILD_CHECK)
        if (cmd.guildIds.isNotEmpty() && ctx.guild?.idLong !in cmd.guildIds) return failure(CheckType.GUILD_ID_CHECK)

        if (ctx.isFromGuild) {
            val channel = ctx.guildChannel
            val member = ctx.member
            val missingUser = props.userPermissions.filterNot { channel != null && member?.hasPermission(channel, it) == true }
            if (missingUser.isNotEmpty()) return CommandFailure.MissingUserPermissionsFailure(ctx, cmd, missingUser)

            val selfMember = if (props.botPermissions.isNotEmpty()) ctx.guild?.selfMember else null
            val missingBot = props.botPermissions.filterNot { channel != null && selfMember?.hasPermission(channel, it) == true }
            if (missingBot.isNotEmpty()) return CommandFailure.MissingBotPermissionsFailure(ctx, cmd, missingBot)

            if (props.nsfw && (channel as? StandardGuildMessageChannel)?.isNSFW != true) return failure(CheckType.NSFW_CHECK)
        }

        if (!listeners.all { it.onCommandAccessCheck(ctx, cmd) }) return failure(CheckType.ACCESS_CHECK)
        if (!cmd.cog.localCheck(ctx, cmd)) return failure(CheckType.LOCAL_CHECK)
        return null
    }
}
