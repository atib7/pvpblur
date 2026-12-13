package dev.pvpblur;

import com.mojang.brigadier.CommandDispatcher;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class PvpBlurClient implements ClientModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("pvpblur");
    private static boolean openScreen;

    @Override
    public void onInitializeClient() {
        BlurConfig.load();

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> register(dispatcher));

        // open the screen on the next tick, otherwise the closing chat window would replace it
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (openScreen) {
                openScreen = false;
                mc.setScreen(new BlurScreen(null));
            }
        });

        ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> MotionBlurRenderer.INSTANCE.close());
    }

    private static void register(CommandDispatcher<FabricClientCommandSource> d) {
        d.register(ClientCommandManager.literal("pvpblur")
            .executes(ctx -> { openScreen = true; return 1; })
            .then(ClientCommandManager.literal("debug").executes(ctx -> {
                Minecraft mc = Minecraft.getInstance();
                if (mc.player != null) {
                    mc.player.displayClientMessage(Component.literal(MotionBlurRenderer.INSTANCE.debug()), false);
                }
                return 1;
            })));
    }
}
