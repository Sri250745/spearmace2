package com.example.spearmace;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import org.lwjgl.glfw.GLFW;

public class SpearMaceClient implements ClientModInitializer {
    private static final double MIN_FALL = 1.5;
    private static final int LUNGE_HOLD_TICKS = 5;

    private static KeyMapping toggleKey;
    private static KeyMapping lungeKey;

    private static boolean enabled = true;
    private static int returnSlot = -1;
    private static boolean attackWasDown = false;
    private static int foodCountdown = -1;
    private static boolean pendingLunge = false;
    private static int swordCountdown = -1; // NEW: axe -> sword

    @Override
    public void onInitializeClient() {
        KeyMapping.Category category =
                KeyMapping.Category.register(Identifier.fromNamespaceAndPath("spearmace", "main"));
        toggleKey = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.spearmace.toggle", InputConstants.Type.KEYSYM, -1, category));
        lungeKey = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.spearmace.spear", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, category));

        ClientTickEvents.START_CLIENT_TICK.register(SpearMaceClient::startTick);
        ClientTickEvents.END_CLIENT_TICK.register(SpearMaceClient::tick);
    }

    private static void startTick(Minecraft mc) {
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null || mc.screen != null) {
            attackWasDown = false;
            foodCountdown = -1;
            pendingLunge = false;
            swordCountdown = -1;
            return;
        }

        // Second half of the G-key lunge: send the click one tick after swapping
        if (pendingLunge) {
            pendingLunge = false;
            KeyMapping.click(InputConstants.getKey(mc.options.keyAttack.saveString()));
        }

        // G key: swap to spear, click, then back to food
        while (lungeKey.consumeClick()) {
            if (!enabled) continue;
            int spear = findHotbar(player, false);
            if (spear >= 0) {
                player.getInventory().setSelectedSlot(spear);
                returnSlot = -1;
                pendingLunge = true;
                foodCountdown = LUNGE_HOLD_TICKS + 1;
            }
        }

        boolean attackDown = mc.options.keyAttack.isDown();
        if (enabled && attackDown && !attackWasDown) {
            ItemStack held = player.getMainHandItem();
            boolean target = targetInCrosshair(mc, player);
            boolean fallingOnTarget = isFalling(player) && target;

            if (!fallingOnTarget) {
                if (isFood(held)) {
                    // FIX: lunge ONLY when food is in the main hand
                    int spear = findHotbar(player, false);
                    if (spear >= 0) {
                        player.getInventory().setSelectedSlot(spear);
                        returnSlot = -1;
                        foodCountdown = LUNGE_HOLD_TICKS;
                    }
                } else if (isAxe(held) && target) {
                    // NEW: axe hit lands this tick, switch to sword shortly after
                    swordCountdown = 2;
                }
            }
        }
        attackWasDown = attackDown;

        // Swap back to food after the lunge
        if (foodCountdown > 0) {
            foodCountdown--;
        } else if (foodCountdown == 0) {
            int food = findFood(player);
            if (food >= 0) player.getInventory().setSelectedSlot(food);
            foodCountdown = -1;
        }

        // Swap to sword after the axe hit
        if (swordCountdown > 0) {
            swordCountdown--;
        } else if (swordCountdown == 0) {
            int sword = findByPathSuffix(player, "_sword");
            if (sword >= 0) player.getInventory().setSelectedSlot(sword);
            swordCountdown = -1;
        }
    }

    private static void tick(Minecraft mc) {
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) {
            returnSlot = -1;
            return;
        }

        while (toggleKey.consumeClick()) {
            enabled = !enabled;
            player.displayClientMessage(
                    Component.literal("Spear/Mace auto-swap: " + (enabled ? "ON" : "OFF")), true);
        }
        if (!enabled) return;

        // Falling onto a target: swap to mace, remember where we were
        if (isFalling(player) && targetInCrosshair(mc, player) && !isMace(player.getMainHandItem())) {
            int mace = findHotbar(player, true);
            if (mace >= 0) {
                if (returnSlot < 0) returnSlot = player.getInventory().getSelectedSlot();
                player.getInventory().setSelectedSlot(mace);
            }
        }

        // Landed: go back to the previous slot
        if (returnSlot >= 0 && player.onGround()) {
            player.getInventory().setSelectedSlot(returnSlot);
            returnSlot = -1;
        }
    }

    private static boolean isFalling(LocalPlayer p) {
        boolean airborne = !p.onGround() && !p.isInWater() && !p.getAbilities().flying && !p.isFallFlying();
        return airborne && p.getDeltaMovement().y < 0 && p.fallDistance >= MIN_FALL;
    }

    private static boolean targetInCrosshair(Minecraft mc, LocalPlayer p) {
        HitResult hit = mc.hitResult;
        return hit instanceof EntityHitResult e
                && e.getEntity() instanceof LivingEntity
                && e.getEntity() != p;
    }

    private static boolean isMace(ItemStack s) { return s.is(Items.MACE); }

    private static boolean isSpear(ItemStack s) { return pathOf(s).endsWith("_spear"); }

    private static boolean isAxe(ItemStack s) { return pathOf(s).endsWith("_axe"); }

    private static boolean isFood(ItemStack s) { return s.has(DataComponents.FOOD); }

    private static String pathOf(ItemStack s) {
        return BuiltInRegistries.ITEM.getKey(s.getItem()).getPath();
    }

    private static int findHotbar(LocalPlayer p, boolean mace) {
        for (int i = 0; i < 9; i++) {
            ItemStack s = p.getInventory().getItem(i);
            if (mace ? isMace(s) : isSpear(s)) return i;
        }
        return -1;
    }

    private static int findByPathSuffix(LocalPlayer p, String suffix) {
        for (int i = 0; i < 9; i++) {
            if (pathOf(p.getInventory().getItem(i)).endsWith(suffix)) return i;
        }
        return -1;
    }

    private static int findFood(LocalPlayer p) {
        for (int i = 0; i < 9; i++) {
            if (isFood(p.getInventory().getItem(i))) return i;
        }
        return -1;
    }
}
