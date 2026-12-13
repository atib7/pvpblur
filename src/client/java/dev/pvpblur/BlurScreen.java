package dev.pvpblur;

import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;

/** Settings screen: open with /pvpblur. Hover any option for an explanation. */
public final class BlurScreen extends Screen {
    private final Screen parent;

    public BlurScreen(Screen parent) {
        super(Component.literal("PvP Blur"));
        this.parent = parent;
    }

    private static final class Slider extends AbstractSliderButton {
        private final String label;
        private final IntFunction<String> fmt;
        private final IntConsumer set;

        Slider(int x, int y, int w, String label, int value, IntFunction<String> fmt, IntConsumer set, String tip) {
            super(x, y, w, 20, Component.empty(), value / 100.0);
            this.label = label;
            this.fmt = fmt;
            this.set = set;
            setTooltip(Tooltip.create(Component.literal(tip)));
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            if (label == null) return;
            setMessage(Component.literal(label + ": " + fmt.apply((int) Math.round(value * 100))));
        }

        @Override
        protected void applyValue() {
            set.accept((int) Math.round(value * 100));
        }
    }

    private static Component onOff(String name, boolean v) {
        return Component.literal(name + ": " + (v ? "ON" : "OFF"));
    }

    private Button toggle(int x, int y, int w, String name, BooleanSupplier get, Consumer<Boolean> set, String tip) {
        return Button.builder(onOff(name, get.getAsBoolean()), b -> {
            set.accept(!get.getAsBoolean());
            b.setMessage(onOff(name, get.getAsBoolean()));
        }).bounds(x, y, w, 20).tooltip(Tooltip.create(Component.literal(tip))).build();
    }

    private static Component fixLabel() {
        return Component.literal("Color fix: " + BlurConfig.colorFix.toUpperCase());
    }

    @Override
    protected void init() {
        int w = 150, gap = 6, step = 24;
        int xl = this.width / 2 - w - gap / 2;
        int xr = this.width / 2 + gap / 2;
        int y = Math.max(10, this.height / 2 - 80);

        addRenderableWidget(toggle(xl, y, w, "Motion Blur", () -> BlurConfig.enabled, v -> BlurConfig.enabled = v,
            "Master switch for the whole effect."));
        addRenderableWidget(toggle(xr, y, w, "Always-on blend", () -> BlurConfig.alwaysOn, v -> BlurConfig.alwaysOn = v,
            "Softly blends each frame with the last one, so moving players and sword swings leave a light trail "
            + "even when your camera is still. Costs some FPS. Turn off for blur only while turning."));

        y += step;
        addRenderableWidget(new Slider(xl, y, w, "Strength", BlurConfig.intensity, v -> v + "%",
            v -> BlurConfig.intensity = v,
            "How long and strong the blur streaks are when you turn the camera."));
        addRenderableWidget(new Slider(xr, y, w, "Linger", BlurConfig.fade, v -> (20 + Math.round(v * 1.6f)) + " ms",
            v -> BlurConfig.fade = v,
            "How long the blur stays after you stop turning. Low = snaps back to sharp instantly (better for "
            + "tracking). High = a smoother, longer trail."));

        y += step;
        addRenderableWidget(new Slider(xl, y, w, "Min turn speed", BlurConfig.threshold, v -> Math.round(v * 1.146f) + "°/s",
            v -> BlurConfig.threshold = v,
            "Turning slower than this does not blur at all. Raise it so small aim corrections stay sharp and only "
            + "fast flicks blur. 0 = blur on every movement."));
        addRenderableWidget(new Slider(xr, y, w, "Sharp center", BlurConfig.clarity, v -> v + "%",
            v -> BlurConfig.clarity = v,
            "Keeps the middle of the screen (your crosshair) sharp while the edges blur. 0 = whole screen blurs."));

        y += step;
        addRenderableWidget(toggle(xl, y, w, "Performance mode", () -> BlurConfig.performance, v -> BlurConfig.performance = v,
            "Always uses cheaper, lower-quality blur. Use this if your FPS drops."));
        addRenderableWidget(toggle(xr, y, w, "Auto quality", () -> BlurConfig.autoPerf, v -> BlurConfig.autoPerf = v,
            "Lowers blur quality automatically when your FPS drops and raises it again when there is room."));

        y += step;
        addRenderableWidget(Button.builder(fixLabel(), b -> {
            BlurConfig.colorFix = switch (BlurConfig.colorFix) {
                case "auto" -> "on";
                case "on" -> "off";
                default -> "auto";
            };
            b.setMessage(fixLabel());
        }).bounds(xl, y, w, 20).tooltip(Tooltip.create(Component.literal(
            "Fixes red and blue being swapped, which happens on some Android renderers. AUTO detects it by itself; "
            + "only change this if colors look wrong."))).build());
        addRenderableWidget(Button.builder(Component.literal("Reset to defaults"), b -> {
            BlurConfig.resetDefaults();
            rebuildWidgets();
        }).bounds(xr, y, w, 20).build());

        y += step;
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose())
            .bounds(this.width / 2 - 75, y, 150, 20).build());
    }

    @Override
    public void onClose() {
        BlurConfig.save();
        this.minecraft.setScreen(parent);
    }
}
