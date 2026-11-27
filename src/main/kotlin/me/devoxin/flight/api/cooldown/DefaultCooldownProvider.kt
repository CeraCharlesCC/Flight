package me.devoxin.flight.api.cooldown

import me.devoxin.flight.api.CommandFunction
import net.dv8tion.jda.api.interactions.commands.Command as JdaCommand
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DefaultCooldownProvider : CooldownProvider {
    private val buckets = ConcurrentHashMap<BucketType, Bucket>()

    override fun tryAcquire(
        id: Long,
        bucketType: BucketType,
        time: Long,
        command: CommandFunction
    ): Boolean {
        val bucket = buckets.computeIfAbsent(bucketType) { Bucket() }
        return bucket.tryAcquire(id, command.identity, time)
    }

    override fun isOnCooldown(id: Long, bucket: BucketType, command: CommandFunction): Boolean {
        return buckets[bucket]?.isOnCooldown(id, command.identity) ?: false
    }

    override fun getCooldownTime(id: Long, bucket: BucketType, command: CommandFunction): Long {
        return buckets[bucket]?.getCooldownRemainingTime(id, command.identity) ?: 0L
    }

    override fun setCooldown(id: Long, bucket: BucketType, time: Long, command: CommandFunction) {
        buckets.computeIfAbsent(bucket) { Bucket() }.setCooldown(id, time, command.identity)
    }

    override fun removeCooldown(id: Long, bucket: BucketType, command: CommandFunction) {
        buckets[bucket]?.removeCooldown(id, command.identity)
    }

    override fun clearCooldowns(command: CommandFunction) {
        val key = command.identity
        buckets.values.forEach { it.clearCooldown(key) }
    }

    override fun clearCooldowns(id: Long, bucket: BucketType) {
        buckets[bucket]?.clearCooldowns(id)
    }

    override fun clearCooldowns() {
        buckets.values.forEach { it.empty() }
    }

    override fun shutdown() {
        buckets.values.forEach { it.shutdown() }
        buckets.clear()
    }

    private val CommandFunction.identity: CommandIdentity
        get() = CommandIdentity(normalizedName, applicationCommandType)

    private data class CommandIdentity(val name: String, val type: JdaCommand.Type?)

    private class Bucket {
        private val sweeperThread = Executors.newSingleThreadScheduledExecutor()
        private val cooldowns = ConcurrentHashMap<Long, MutableMap<CommandIdentity, Long>>()

        fun tryAcquire(id: Long, commandKey: CommandIdentity, time: Long): Boolean {
            val now = System.currentTimeMillis()
            val expiresAt = now + time

            var acquired = false

            cooldowns.compute(id) { _, existing ->
                val map = existing ?: ConcurrentHashMap<CommandIdentity, Long>()

                val current = map[commandKey]
                if (current == null || current <= now) {
                    map[commandKey] = expiresAt
                    acquired = true
                }

                map.ifEmpty { null }
            }

            if (acquired) {
                scheduleCooldownCleanup(id, commandKey, expiresAt, time)
            }

            return acquired
        }

        fun isOnCooldown(id: Long, commandKey: CommandIdentity): Boolean {
            return getCooldownRemainingTime(id, commandKey) > 0L
        }

        fun getCooldownRemainingTime(id: Long, commandKey: CommandIdentity): Long {
            val expiresAt = cooldowns[id]?.get(commandKey) ?: return 0L
            val remaining = expiresAt - System.currentTimeMillis()
            return remaining.coerceAtLeast(0L)
        }

        fun setCooldown(id: Long, time: Long, commandKey: CommandIdentity) {
            val expiresAt = System.currentTimeMillis() + time

            cooldowns.compute(id) { _, existing ->
                val entityCooldowns = existing ?: ConcurrentHashMap()
                entityCooldowns[commandKey] = expiresAt
                entityCooldowns
            }

            scheduleCooldownCleanup(id, commandKey, expiresAt, time)
        }

        private fun scheduleCooldownCleanup(
            id: Long,
            commandKey: CommandIdentity,
            expiresAt: Long,
            delay: Long
        ) {
            sweeperThread.schedule(
                {
                    val now = System.currentTimeMillis()

                    cooldowns.compute(id) { _, map ->
                        if (map == null) {
                            return@compute null
                        }

                        val stored = map[commandKey]

                        if (stored != null && stored == expiresAt && stored <= now) {
                            map.remove(commandKey)
                        }

                        map.ifEmpty { null }
                    }
                },
                delay,
                TimeUnit.MILLISECONDS
            )
        }

        fun removeCooldown(id: Long, commandKey: CommandIdentity) {
            cooldowns.computeIfPresent(id) { _, map ->
                map.remove(commandKey)
                map.ifEmpty { null }
            }
        }

        fun clearCooldown(commandKey: CommandIdentity) {
            cooldowns.keys.forEach { id ->
                cooldowns.computeIfPresent(id) { _, map ->
                    map.remove(commandKey)
                    map.ifEmpty { null }
                }
            }
        }

        fun clearCooldowns(id: Long) {
            cooldowns.remove(id)
        }

        fun empty() {
            cooldowns.clear()
        }

        fun shutdown() {
            sweeperThread.shutdownNow()
            cooldowns.clear()
        }
    }
}
