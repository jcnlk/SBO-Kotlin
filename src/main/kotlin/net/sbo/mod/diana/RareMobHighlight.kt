package net.sbo.mod.diana

import net.azureaaron.renderchest.api.CustomGlowCallback
import net.azureaaron.renderchest.api.GlowConstants
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.util.ARGB
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.sbo.mod.SBO.mc
import net.sbo.mod.settings.categories.RareMobs
import net.sbo.mod.utils.render.RenderUtils3D
import net.sbo.mod.utils.game.World.isValidEntityInHub
import net.sbo.mod.utils.events.annotations.SboModule

/** Tracks rare Diana mobs, supplies their glow colors to Render Chest and optionally draws tracers to them. */
@SboModule
object RareMobHighlight {
    fun init() {
        CustomGlowCallback.EVENT.register { entity, state ->
            if (RareMobs.simpleMobHighlight || entity.isInvisible) return@register GlowConstants.NO_GLOW
            if (LynxHighlight.isHittable(entity)) return@register ARGB.opaque(RareMobs.lynxGlowColor)
            if (!RareMobs.HighlightRareMobs) return@register GlowConstants.NO_GLOW

            val rareMob = DianaMobBodies.rareMobs[entity] ?: return@register GlowConstants.NO_GLOW
            if (DianaMobBodies.skipVisuals(entity)) return@register GlowConstants.NO_GLOW
            // Render Chest reserves non-opaque values for special glow modes.
            val color = ARGB.opaque(rareMob.glowColor)
            if (RareMobs.HighlightDepthCheck) {
                color
            } else {
                // Vanilla outlines render through walls; Render Chest custom glow uses scene depth.
                state.outlineColor = color
                GlowConstants.NO_GLOW
            }
        }
    }

    internal fun isRareMobWithin(entity: Entity, range: Double): Boolean =
        DianaMobBodies.rareMobs.keys.any { it.isValidEntityInHub() && it.distanceToSqr(entity) <= range * range }

    internal fun drawTracers(context: LevelRenderContext) {
        if (!RareMobs.RareMobTracers) return
        for ((mob, type) in DianaMobBodies.rareMobs) {
            if (!mob.isValidEntityInHub() || DianaMobBodies.skipVisuals(mob)) continue
            RenderUtils3D.drawLineFromCrosshair(context, mob.boundingBox.center, type.glowColor, 2f)
        }
    }

    internal fun drawBoxes(context: LevelRenderContext) {
        if (!RareMobs.simpleMobHighlight) return
        val rareMobs = DianaMobBodies.rareMobs
        val cats = LynxHighlight.hittableCats
        if (rareMobs.isEmpty() && cats.isEmpty()) return
        val partialTick = mc.deltaTracker.getGameTimeDeltaPartialTick(true)

        fun draw(mob: LivingEntity, color: Int) {
            if (mob.isInvisible || !mob.isValidEntityInHub()) return
            val offset = mob.getPosition(partialTick).subtract(mob.position())
            RenderUtils3D.drawOutline(context, mob.boundingBox.move(offset), color)
        }

        if (RareMobs.HighlightRareMobs) {
            for ((mob, type) in rareMobs) {
                if (!DianaMobBodies.skipVisuals(mob)) draw(mob, type.glowColor)
            }
        }
        if (RareMobs.highlightLynx) {
            for (cat in cats) draw(cat, RareMobs.lynxGlowColor)
        }
    }
}
