package me.devoxin.flight.internal.parsers

import me.devoxin.flight.api.context.MessageContext
import net.dv8tion.jda.api.entities.Member

class MemberParser : Parser<Member> {
    override fun parse(ctx: MessageContext, param: String): Member? {
        val snowflake = SnowflakeParser.INSTANCE.parse(ctx, param)?.resolved

        val member = when {
            snowflake != null -> ctx.message.mentions.members.firstOrNull { it.user.idLong == snowflake }
                ?: ctx.guild?.getMemberById(snowflake)

            param.length > 5 && param[param.length - 5] == '#' ->
                ctx.guild?.memberCache?.singleOrNull { it.user.asTag == param }

            else -> ctx.guild?.memberCache?.singleOrNull { it.user.name == param }
        }

        return member
    }
}
