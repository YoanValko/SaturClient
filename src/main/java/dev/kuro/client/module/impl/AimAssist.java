package dev.kuro.client.module.impl;

import dev.kuro.client.event.EventHandler;
import dev.kuro.client.event.events.RenderEvent;
import dev.kuro.client.module.Category;
import dev.kuro.client.module.Module;
import dev.kuro.client.setting.Setting;
import dev.kuro.client.util.AssistAim;
import dev.kuro.client.util.RotationEngine;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

/**
 * Aim Assist. The aim itself (lead, smoothing, hand wobble, mouse-step quantisation) lives in util/AssistAim so that
 * Silent Aura and Trigger Bot can use exactly the same aim with a stronger pull.
 *
 * Saturn Client - Improved aim assist with better targeting and prediction.
 */
public class AimAssist extends Module {
    // Distance & targeting
    private final Setting.Num distance = add(new Setting.Num("Distance", 4.5, 1.0, 8.0, 0.1));
    private final Setting.Num maxAngle = add(new Setting.Num("Max Angle", 90, 1, 360, 1));
    private final Setting.Bool aimVertically = add(new Setting.Bool("Aim Vertically", false));
    private final Setting.Num horizontalSpeed = add(new Setting.Num("Horizontal Speed", 5.0, 1.0, 10.0, 0.1));
    private final Setting.Num verticalSpeed = add(new Setting.Num("Vertical Speed", 5.0, 1.0, 10.0, 0.1));

    // Target filtering
    private final Setting.Bool players = add(new Setting.Bool("Players", true));
    private final Setting.Bool mobs = add(new Setting.Bool("Mobs", false));
    private final Setting.Bool self = add(new Setting.Bool("Self", false));
    private final Setting.Bool friends = add(new Setting.Bool("Friends", true));
    private final Setting.Bool visCheck = add(new Setting.Bool("Visible only", true));
    private final Setting.Bool healthCheck = add(new Setting.Bool("Health check", false));

    // Aim behavior
    private final Setting.Bool requireMouseDown = add(new Setting.Bool("Require Mouse Down", true));
    private final Setting.Bool autoSwitch = add(new Setting.Bool("Auto switch to targets", false));
    private final Setting.Num stability = add(new Setting.Num("Stability", 1.0, 0.1, 2.0, 0.05));
    private final Setting.Bool resetOnClear = add(new Setting.Bool("Reset on target clear", true));

    private LivingEntity target;
    private LivingEntity lastTarget;
    private final AssistAim aim = new AssistAim();

    public AimAssist() { super("Aim Assist", Category.GLAZE); }

    @Override
    protected void onEnable() { aim.reset(); lastTarget = null; }

    @Override
    protected void onDisable() { target = null; lastTarget = null; aim.reset(); }

    @EventHandler
    public void onRender(RenderEvent event) {
        if (mc.player == null || mc.level == null) return;

        if (requireMouseDown.value && !mc.options.keyAttack.isDown()) {
            aim.reset();
            return;
        }

        if (target == null || !target.isAlive() || mc.player.distanceTo(target) > distance.value) {
            target = findTarget();
            if (target == null) {
                aim.reset();
                return;
            }
        }

        float[] d = aim.step(target, mc.player.getYRot(), mc.player.getXRot(),
                horizontalSpeed.value, verticalSpeed.value, aimVertically.value, 1f, 1f);
        if (d != null) {
            // applyTrackedMouseDelta takes mouse units: yaw += x * 0.15, pitch -= y * 0.15 (so the pitch is passed negated)
            RotationEngine.PlayerMouseRotationApplier.applyTrackedMouseDelta(d[0] / 0.15f, -d[1] / 0.15f);
        }
    }

    private LivingEntity findTarget() {
        LivingEntity best = null;
        double bestDist = distance.value;

        // Track target stability - prefer keeping current target if still valid
        if (target != null && isValidTarget(target)) {
            double dist = mc.player.distanceTo(target);
            if (dist < distance.value && (bestDist <= 0 || dist < bestDist)) {
                return target;
            }
        }

        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof LivingEntity le) || le == mc.player || !le.isAlive()) continue;

            // Filter by type
            if (le instanceof Player p) {
                if (!players.value) continue;
                if (!friends.value && dev.kuro.client.util.Friends.is(p)) continue;
            } else {
                if (!mobs.value) continue;
            }

            // Skip self if disabled
            if (le == mc.player && !self.value) continue;

            double d = mc.player.distanceTo(le);
            if (d >= bestDist) continue;

            // Visibility check
            if (visCheck.value && !mc.player.hasLineOfSight(le)) continue;

            // Health check - skip near-death targets if enabled
            if (healthCheck.value && le instanceof Player p && p.getHealth() <= 1.0f) continue;

            bestDist = d;
            best = le;
        }

        // Auto-switch behavior
        if (best != null && autoSwitch.value && target != null && target != best && mc.options.keyAttack.isDown()) {
            // Smooth transition to new target
            target = best;
        }

        return best;
    }

    /** Check if entity is a valid target according to current settings */
    private boolean isValidTarget(LivingEntity le) {
        if (le == null || !le.isAlive() || le == mc.player) return false;
        if (le instanceof Player p) {
            if (!players.value) return false;
            if (!friends.value && dev.kuro.client.util.Friends.is(p)) return false;
        } else {
            if (!mobs.value) return false;
        }
        if (visCheck.value && !mc.player.hasLineOfSight(le)) return false;
        return true;
    }
}
