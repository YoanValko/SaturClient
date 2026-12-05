package dev.kuro.client.module.impl;

import dev.kuro.client.module.Category;
import dev.kuro.client.module.Module;
import dev.kuro.client.setting.Setting;
import dev.kuro.client.util.Friends;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.HitResult;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.ItemStack;

/**
 * Kill Aura - Saturn Client improved auto-clicker.
 * Attacks the nearest valid target within range whenever the weapon is charged.
 * Enhanced with better targeting, weapon checking, and anti-detection.
 */
public class KillAura extends Module {
    // Range & targeting
    private final Setting.Num range = add(new Setting.Num("Range", 3.5, 1.0, 6.0, 0.1));
    private final Setting.Num fov = add(new Setting.Num("FOV limit", 180, 1, 180, 1));
    
    // Target filtering
    private final Setting.Bool players = add(new Setting.Bool("Players", true));
    private final Setting.Bool mobs = add(new Setting.Bool("Mobs", false));
    private final Setting.Bool friends = add(new Setting.Bool("Attack friends", false));
    private final Setting.Bool visCheck = add(new Setting.Bool("Visible only", true));
    private final Setting.Bool healthCheck = add(new Setting.Bool("Low health only", false));
    private final Setting.Num minHealth = add(new Setting.Num("Min health", 0, 0, 20, 0.5));
    private final Setting.Bool antiBot = add(new Setting.Bool("Anti Bot", true));
    
    // Weapon & swing settings
    private final Setting.Num cooldown = add(new Setting.Num("Min charge", 0.95, 0.1, 1.0, 0.05));
    private final Setting.Bool onlyWeapon = add(new Setting.Bool("Weapon only", false));
    private final Setting.Bool swing = add(new Setting.Bool("Swing", true));

    public KillAura() { super("Kill Aura", Category.COMBAT); }

    @Override
    public void onTick() {
        if (mc.player == null || mc.level == null || mc.gameMode == null) return;
        if (mc.screen != null || Freecam.active()) return;
        if (mc.player.isUsingItem()) return;
        if (mc.player.isSpectator()) return;

        // Require weapon only
        if (onlyWeapon.value && !isWeapon(mc.player.getMainHandItem())) return;

        Entity best = null;
        double bestD = range.value;

        // Calculate FOV limit
        double maxFovRad = Math.toRadians(fov.intValue());

        for (Entity e : mc.level.entitiesForRendering()) {
            if (!valid(e)) continue;

            // Visibility check
            if (visCheck.value && !mc.player.hasLineOfSight(e)) continue;

            double d = mc.player.distanceTo(e);
            if (d >= bestD) continue;

            // FOV check
            if (maxFovRad < Math.PI) {
                HitResult hr = mc.hitResult;
                if (hr != null && hr.getType() != HitResult.Type.MISS) {
                    // Use crosshair angle for FOV
                    double dx = e.getX() - mc.player.getX();
                    double dz = e.getZ() - mc.player.getZ();
                    double angle = Math.atan2(dz, dx) - Math.toRadians(mc.player.getYRot() + 90);
                    if (Math.abs(angle) > maxFovRad) continue;
                }
            }

            // Health check
            if (healthCheck.value && isLivingWithHealth(e, minHealth.intValue())) continue;

            bestD = d;
            best = e;
        }
        if (best == null) return;

        AutoWeapon.onTarget(best);                              // Auto Weapon: right weapon for this target

        // charge of the item you hold; an axe hit on a shield / a mace smash does not wait for it (Auto Weapon decides)
        if (!AutoWeapon.bypass(best) && AutoWeapon.progress() < cooldown.value) return;
        if (!AutoWeapon.readyToAttack()) return;                // the slot was changed this tick: hit next tick

        if (swing.value) {
            AttackPackets.hit(best);                            // swing + attack; sent before the next movement packet
        } else {
            // Silent hit without swing animation
            if (mc.gameMode != null) {
                mc.gameMode.attack(mc.player, (LivingEntity) best);
            }
        }
    }

    private boolean valid(Entity e) {
        if (e == mc.player || !e.isAlive()) return false;
        if (e.isSpectator()) return false;
        
        if (e instanceof Player p) {
            if (!players.value) return false;
            if (!friends.value && Friends.shield(p)) return false;
            if (antiBot.value && AntiBot.isBot(p)) return false;
            return true;
        }
        return e instanceof LivingEntity && mobs.value;
    }

    private boolean isLivingWithHealth(Entity e, int minHealth) {
        if (!(e instanceof LivingEntity le)) return false;
        if (!(e instanceof Player p)) return false;
        return p.getHealth() > minHealth;
    }

    private static boolean isWeapon(ItemStack stack) {
        if (stack.isEmpty()) return false;
        return stack.is(ItemTags.SWORDS) || stack.is(ItemTags.AXES)
                || stack.is(net.minecraft.world.item.Items.MACE)
                || stack.is(net.minecraft.world.item.Items.TRIDENT)
                || stack.is(net.minecraft.world.item.Items.BOW)
                || stack.is(net.minecraft.world.item.Items.CROSSBOW);
    }
}