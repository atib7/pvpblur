package dev.pvpblur.mixin;

import dev.pvpblur.MotionBlurRenderer;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Runs the blur right after the 3D world is drawn and before the HUD, so the HUD stays sharp. */
@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
    /**
     * Remembers the FOV the game really renders the world with (sprinting, speed effects, bow draw, underwater...).
     * The return type is double on some versions and float on others, so it is read as a Number.
     */
    @Inject(method = "getFov", at = @At("RETURN"), require = 0)
    private void pvpblur$captureFov(Camera camera, float partialTick, boolean changingFov, CallbackInfoReturnable<?> cir) {
        if (!changingFov) return;   // false = the hand's fixed FOV, not the world's
        Object v = cir.getReturnValue();
        if (v instanceof Number n) {
            float f = n.floatValue();
            if (f > 1f && f < 180f) MotionBlurRenderer.renderedFov = f;
        }
    }

    // require = 0: if a Minecraft version names this differently the mod does nothing instead of crashing the game
    @Inject(method = "renderLevel", at = @At("TAIL"), require = 0)
    private void pvpblur$afterWorld(CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        MotionBlurRenderer.INSTANCE.render(mc, mc.gameRenderer.getMainCamera());
    }
}
