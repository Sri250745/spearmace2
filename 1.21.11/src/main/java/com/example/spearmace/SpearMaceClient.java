\package com.example.spearmace;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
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
    // Ticks to wait after the axe hit before the mace swings (20 ticks = 1 second).
    // Targets ignore weaker damage for ~10 ticks after a hit, so keep this at 11 or more.
    private static final int MACE_DELAY_TICKS = 11;

    private static KeyMapping toggleKey;
    private static KeyMapping lungeKey;

    private static boolean enabled = true;
    private static int returnSlot = -1;
    private static boolean attackWasDown = false;
    private static int foodCountdown = -1;
    private static boolean pendingLunge = false;
    private static int swordCountdown = -1;
    private static int comboTicks = -1; // countdown to the mace swing after an axe hit

    @Override
    public void onInitializeClient() {
        KeyMapping.Category category =
                KeyMapping.Category.register(Identifier.fromNamespaceAndPath("spearmace", "main"));
        toggleKey = KeyBindingHelper.registerKeyBinding(
                new KeyMapping("key.spearmace.toggle", InputConstants.Type.KEYSYM, -1, category));
        lungeKey = KeyBindingHelper.registerKeyBinding(
                new KeyMapping("key.spearmace.spear", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, category));

        ClientTickEvents.START_CLIENT_TICK.register(SpearMaceClient::startTick);
        ClientTickEvents.END_CLIENT_TICK.register(SpearMaceClient::tick);
    }

    private static void clickAttack(Minecraft mc) {
        KeyMapping.click(InputConstants.getKey(mc.options.keyAttack.saveString()));
    }

    private static void startTick(Minecraft mc) {
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null || mc.screen != null) {
            attackWasDown = false;
            foodCountdown = -1;
            pendingLunge = false;
            swordCountdown = -1;
            comboTicks = -1;
            return;
        }

        // Axe combo: after the delay, swap to mace and swing in the same tick
        if (comboTicks > 0) {
            comboTicks--;
        } else if (comboTicks == 0) {
            comboTicks = -1;
            int mace = findHotbar(player, true);
            if (mace >= 0) {
                player.getInventory().setSelectedSlot(mace);
                returnSlot = -1;
                clickAttack(mc);
                swordCountdown = 3;
            } else {
                swordCountdown = 2;
            }
        }

        if (pendingLunge) {
            pendingLunge = false;
            clickAttack(mc);
        }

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
        if (enabled && attackDown && !attackWasDown && comboTicks < 0) {
            ItemStack held = player.getMainHandItem();
            boolean target = targetInCrosshair(mc, player);
            boolean falling = isFalling(player);

            if (isAxe(held) && target) {
                if (falling) {
                    comboTicks = MACE_DELAY_TICKS; // axe stun -> (wait) -> mace -> sword
                } else {
                    swordCountdown = 2;            // axe hit -> sword
                }
            } else if (isFood(held) && !(falling && target)) {
                int spear = findHotbar(player, false);
                if (spear >= 0) {
                    player.getInventory().setSelectedSlot(spear);
                    returnSlot = -1;
                    foodCountdown = LUNGE_HOLD_TICKS;
                }
            }
        }
        attackWasDown = attackDown;

        if (foodCountdown > 0) {
            foodCountdown--;
        } else if (foodCountdown == 0) {
            int food = findFood(player);
            if (food >= 0) player.getInventory().setSelectedSlot(food);
            foodCountdown = -1;
        }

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

        // Auto-swap to mace when falling onto a target (skipped with an axe in hand)
        ItemStack held = player.getMainHandItem();
        if (comboTicks < 0 && !isAxe(held)
                && isFalling(player) && targetInCrosshair(mc, player) && !isMace(held)) {
            int mace = findHotbar(player, true);
            if (mace >= 0) {
                if (returnSlot < 0) returnSlot = player.getInventory().getSelectedSlot();
                player.getInventory().setSelectedSlot(mace);
            }
        }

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
