package net.sbo.mod.diana.automation

import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.item.ItemStack
import net.sbo.mod.SBO
import net.sbo.mod.diana.guesses.PreciseGuessBurrow
import net.sbo.mod.settings.categories.Burrows
import net.sbo.mod.settings.categories.Warps
import net.sbo.mod.utils.events.annotations.SboEvent
import net.sbo.mod.utils.events.impl.diana.DianaTargetDetectedEvent
import net.sbo.mod.utils.events.impl.diana.DianaTargetSource
import net.sbo.mod.utils.events.impl.game.PlayerInteractEvent
import net.sbo.mod.utils.events.impl.game.TickEvent
import net.sbo.mod.utils.events.impl.game.WorldChangeEvent
import net.sbo.mod.utils.game.ItemLookup
import net.sbo.mod.utils.game.World
import net.sbo.mod.utils.game.isDianaSpade
import net.sbo.mod.utils.math.SboVec
import net.sbo.mod.utils.waypoint.WaypointManager
import java.time.Duration

object DianaAutomation {
    private val arrowGuessSettleTime = Duration.ofMillis(100)
    private val preciseGuessSettleTime = Duration.ofMillis(250)
    private val targetLifetime = Duration.ofSeconds(3)
    private val spadeCooldown = Duration.ofMillis(750)
    private val spadeResultTimeout = Duration.ofMillis(1200)

    private data class PendingTarget(
        val source: DianaTargetSource,
        val pos: SboVec,
        val updatedAtNs: Long
    )

    private data class SpadeFallback(
        val requestedAtNs: Long
    )

    private data class WarpedTarget(
        val source: DianaTargetSource,
        val pos: SboVec,
        val warpedAtNs: Long
    )

    private var pendingTarget: PendingTarget? = null
    private var spadeRequestedAtNs: Long? = null
    private var spadeFallback: SpadeFallback? = null
    private var lastAirSpadeUseNs = 0L
    private var lastAutoUseSpadeNs = 0L
    private var lastWarpedTarget: WarpedTarget? = null

    @SboEvent
    fun onTargetDetected(event: DianaTargetDetectedEvent) {
        val client = SBO.mc
        val level = client.level ?: return
        client.execute {
            if (client.level === level) handleTargetDetected(event)
        }
    }

    private fun handleTargetDetected(event: DianaTargetDetectedEvent) {
        if (World.getWorld() != "Hub") return
        if (Warps.autoWarp && pendingTarget?.source == DianaTargetSource.RARE_MOB &&
            event.source != DianaTargetSource.RARE_MOB) return
        if (event.source == DianaTargetSource.ARROW_GUESS && event.pos == null) {
            requestSpadeUse()
            return
        }
        if (!Warps.autoWarp) return

        when (event.source) {
            DianaTargetSource.RARE_MOB -> {
                spadeRequestedAtNs = null
                spadeFallback = null
                lastAirSpadeUseNs = 0L
                queueTarget(event.source, event.pos ?: return)
            }
            DianaTargetSource.ARROW_GUESS -> queueTarget(event.source, event.pos ?: return)
            DianaTargetSource.SPADE_GUESS -> handleSpadeGuess(event.pos ?: return)
        }
    }

    /** Whether the last automatic spade use was moments ago and got no answer, like without mana. */
    internal fun lastUseFailed(): Boolean =
        lastAutoUseSpadeNs != 0L && System.nanoTime() - lastAutoUseSpadeNs <= targetLifetime.toNanos() &&
            !PreciseGuessBurrow.spadeAnswered

    /**
     * @param isRetry Whether SBO only asks again because the last use failed. Following that would use the spade over
     *  and over at the same spot, so the retry is left to the player.
     */
    internal fun requestSpadeUse(isRetry: Boolean = false) {
        if (isRetry) return
        if (!Warps.autoUseSpade || !Burrows.spadeGuess) return
        if (Warps.autoWarp && pendingTarget?.source == DianaTargetSource.RARE_MOB) return
        if (spadeRequestedAtNs == null) spadeRequestedAtNs = System.nanoTime()
    }

    private fun handleSpadeGuess(pos: SboVec) {
        val now = System.nanoTime()
        val followsAirUse = now - lastAirSpadeUseNs <= targetLifetime.toNanos()
        if (spadeFallback == null && !followsAirUse) return

        spadeFallback = null
        queueTarget(DianaTargetSource.SPADE_GUESS, pos, now)
    }

    private fun queueTarget(source: DianaTargetSource, pos: SboVec, now: Long = System.nanoTime()) {
        pendingTarget = PendingTarget(source, pos, now)
    }

    @SboEvent
    fun onPlayerInteract(event: PlayerInteractEvent) {
        if (event.action != "useItem" && event.action != "useBlock") return
        if (!isSpade(event.player.mainHandItem)) return
        lastAirSpadeUseNs = System.nanoTime()
    }

    @SboEvent
    fun onTick(event: TickEvent) {
        if (World.getWorld() != "Hub") {
            pendingTarget = null
            spadeRequestedAtNs = null
            spadeFallback = null
            return
        }

        val now = System.nanoTime()
        handleSpadeRequest(now)
        if (!Warps.autoWarp) {
            pendingTarget = null
            spadeFallback = null
            return
        }

        handleSpadeTimeout(now)
        if (spadeRequestedAtNs != null || spadeFallback != null) return

        val target = pendingTarget ?: return
        if (now - target.updatedAtNs > targetLifetime.toNanos()) {
            pendingTarget = null
            return
        }

        val settleTime = when (target.source) {
            DianaTargetSource.ARROW_GUESS -> arrowGuessSettleTime
            DianaTargetSource.SPADE_GUESS -> preciseGuessSettleTime
            DianaTargetSource.RARE_MOB -> Duration.ZERO
        }
        if (now - target.updatedAtNs < settleTime.toNanos()) return

        val lastWarp = lastWarpedTarget
        if (lastWarp?.source == target.source && lastWarp.pos == target.pos &&
            now - lastWarp.warpedAtNs <= targetLifetime.toNanos()) {
            pendingTarget = null
            spadeFallback = null
            return
        }
        if (WaypointManager.tryWarp) return

        when (target.source) {
            DianaTargetSource.RARE_MOB -> WaypointManager.warpToRareMob()
            DianaTargetSource.ARROW_GUESS,
            DianaTargetSource.SPADE_GUESS -> WaypointManager.warpToGuess()
        }
        pendingTarget = null
        spadeFallback = null

        if (WaypointManager.tryWarp) {
            lastWarpedTarget = WarpedTarget(target.source, target.pos, now)
        }
    }

    private fun handleSpadeTimeout(now: Long) {
        val fallback = spadeFallback ?: return
        if (now - fallback.requestedAtNs < spadeResultTimeout.toNanos()) return

        spadeFallback = null
    }

    private fun handleSpadeRequest(now: Long) {
        val requestedAt = spadeRequestedAtNs ?: return
        if (!Warps.autoUseSpade || !Burrows.spadeGuess || now - requestedAt >= spadeResultTimeout.toNanos()) {
            spadeRequestedAtNs = null
            return
        }
        if (now - lastAutoUseSpadeNs < spadeCooldown.toNanos() || PreciseGuessBurrow.isSpadeTrailActive(now)) return

        spadeRequestedAtNs = null
        if (useSpade(now) && Warps.autoWarp) spadeFallback = SpadeFallback(now)
    }

    private fun isSpade(stack: ItemStack): Boolean = ItemLookup(stack).isDianaSpade()

    private fun useSpade(now: Long): Boolean {
        val client = SBO.mc
        if (client.gui.screen() != null) return false
        val player = client.player ?: return false
        val gameMode = client.gameMode ?: return false
        val inventory = player.inventory
        val spadeSlot = (0..8).firstOrNull { slot ->
            val stack = inventory.getItem(slot)
            isSpade(stack)
        } ?: return false

        if (inventory.selectedSlot != spadeSlot) {
            inventory.setSelectedSlot(spadeSlot)
            player.connection.send(ServerboundSetCarriedItemPacket(spadeSlot))
        }

        if (gameMode.useItem(player, InteractionHand.MAIN_HAND) == InteractionResult.FAIL) return false
        lastAutoUseSpadeNs = now
        lastAirSpadeUseNs = now
        //#if MC > 26.2
        //$$ player.swing(InteractionHand.MAIN_HAND, player.mainHandItem.interactAnimation, false)
        //#else
        player.swing(InteractionHand.MAIN_HAND)
        //#endif
        return true
    }

    @SboEvent
    fun onWorldChange(event: WorldChangeEvent) {
        pendingTarget = null
        spadeRequestedAtNs = null
        spadeFallback = null
        lastAirSpadeUseNs = 0L
        lastWarpedTarget = null
    }
}
