package me.devoxin.flight.api

import kotlinx.coroutines.delay
import me.devoxin.flight.api.annotations.Command
import me.devoxin.flight.api.command.Cog
import me.devoxin.flight.api.command.CommandRegistry
import me.devoxin.flight.api.context.Context
import me.devoxin.flight.api.execution.BlockingExecutionPolicy
import me.devoxin.flight.api.execution.CommandExecutionOptions
import me.devoxin.flight.api.exceptions.CommandInvocationException
import me.devoxin.flight.internal.execution.CommandExecutionCoordinator
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame

class InvocationFailureRegressionTest {
    @Test
    fun `blocking and suspend handlers preserve nested failure causes`() {
        val cog = NestedFailureCog()
        val registry = CommandRegistry().apply { register(cog) }
        val context = Proxy.newProxyInstance(
            Context::class.java.classLoader,
            arrayOf(Context::class.java)
        ) { _, _, _ -> error("Unexpected context access") } as Context

        for (policy in BlockingExecutionPolicy.entries) {
            val coordinator = CommandExecutionCoordinator(
                CommandExecutionOptions(blockingExecutionPolicy = policy, defaultTimeoutMillis = 1_000)
            )
            try {
                for (name in listOf("nested_blocking", "nested_immediate", "nested_suspended")) {
                    val command = registry.findMessageCommand(name)!!
                    val result = CompletableFuture<Pair<Boolean, Throwable?>>()
                    coordinator.executeCommand(command, context, hashMapOf()) { success, error ->
                        result.complete(success to error)
                    }
                    val (success, error) = result.get(3, TimeUnit.SECONDS)
                    assertFalse(success)
                    assertSame(cog.failure, assertIs<CommandInvocationException>(error).cause)
                }
            } finally {
                coordinator.shutdown()
            }
        }
    }
}

class NestedFailureCog : Cog {
    val failure = IllegalStateException("outer command failure", IllegalArgumentException("inner cause"))

    @Command
    fun nested_blocking(ctx: Context) {
        throw failure
    }

    @Command
    suspend fun nested_immediate(ctx: Context) {
        throw failure
    }

    @Command
    suspend fun nested_suspended(ctx: Context) {
        delay(10)
        throw failure
    }
}
