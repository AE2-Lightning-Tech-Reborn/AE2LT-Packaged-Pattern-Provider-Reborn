package com.moakiee.ae2lt.packaged.client;

import java.util.WeakHashMap;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

import appeng.client.gui.me.crafting.CraftConfirmScreen;

import com.moakiee.ae2lt.packaged.menu.CoreOrderConfirmation;
import com.moakiee.ae2lt.packaged.mixin.client.CraftConfirmScreenAccessor;

public final class CoreOrderConfirmationUi {
    private record ButtonState(Component label, int width, Component description, Tooltip tooltip) {}
    private static final WeakHashMap<Button, ButtonState> BUTTONS = new WeakHashMap<>();
    private CoreOrderConfirmationUi() {}

    // Run after all native/LT render updates, which also set the shared start button's active state.
    public static void update(CraftConfirmScreen screen) {
        if (!(screen.getMenu() instanceof CoreOrderConfirmation state)) {
            return;
        }
        var start = ((CraftConfirmScreenAccessor) screen).ae2ltpp$startButton();
        String mode = state.ae2ltpp$coreMode();
        if (mode == null || mode.isEmpty()) {
            var previous = BUTTONS.remove(start);
            if (previous != null) {
                start.setMessage(previous.label());
                start.setTooltip(null);
                start.setX(start.getX() + start.getWidth() - previous.width());
                start.setWidth(previous.width());
            }
            return;
        }
        var previous = BUTTONS.computeIfAbsent(start,
                button -> new ButtonState(button.getMessage(), button.getWidth(), null, null));
        var label = Component.translatable("ae2ltpp.terminal." + mode);
        start.setMessage(label);
        int width = Math.max(previous.width(), Minecraft.getInstance().font.width(label) + 12);
        start.setX(start.getX() + start.getWidth() - width);
        start.setWidth(width);
        var description = state.ae2ltpp$coreDescription();
        if (description == null) {
            description = Component.empty();
        }
        if (!description.equals(previous.description())) {
            previous = new ButtonState(previous.label(), previous.width(), description, Tooltip.create(description));
            BUTTONS.put(start, previous);
        }
        // LT refreshes the start button tooltip every frame.
        start.setTooltip(previous.tooltip());
        if (state.ae2ltpp$coreBlocked()) {
            start.active = false;
        }
    }
}
