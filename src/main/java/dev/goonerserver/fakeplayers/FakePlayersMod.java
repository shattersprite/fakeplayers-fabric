package dev.goonerserver.fakeplayers;

import java.nio.file.Path;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FakePlayersMod implements ModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("fakeplayers");

    private static ModConfig config = new ModConfig();
    private static @Nullable BotManager manager;

    @Override
    public void onInitialize() {
        reloadConfig();

        // a client may start several integrated servers over its lifetime
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            manager = new BotManager(server);
            manager.start();
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(_ -> {
            if (manager != null) {
                manager.stop();
            }
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(_ -> manager = null);
        ServerTickEvents.END_SERVER_TICK.register(_ -> {
            if (manager != null) {
                manager.tick();
            }
        });

        ServerPlayConnectionEvents.JOIN.register((listener, _, _) -> {
            if (manager != null) {
                manager.onPlayerJoined(listener.getPlayer());
            }
        });
        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, _) -> {
            if (manager != null) {
                manager.chat().onChat(sender, message.decoratedContent().getString());
            }
        });
        ServerMessageEvents.GAME_MESSAGE.register((_, message, overlay) -> {
            if (manager != null && !overlay) {
                manager.chat().onGameMessage(message.getString());
            }
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, _, _) -> FakePlayerCommand.register(dispatcher));
    }

    public static ModConfig config() {
        return config;
    }

    public static @Nullable BotManager manager() {
        return manager;
    }

    static void reloadConfig() {
        config = ModConfig.load(configFile());
    }

    static void saveConfig(MinecraftServer server) {
        config.save(configFile());
        server.invalidateStatus();
    }

    private static Path configFile() {
        return FabricLoader.getInstance().getConfigDir().resolve("fakeplayers.json");
    }
}
