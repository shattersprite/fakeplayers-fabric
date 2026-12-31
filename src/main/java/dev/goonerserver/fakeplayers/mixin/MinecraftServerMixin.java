package dev.goonerserver.fakeplayers.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.goonerserver.fakeplayers.BotManager;
import dev.goonerserver.fakeplayers.FakePlayersMod;
import net.minecraft.network.protocol.status.ServerStatus;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(MinecraftServer.class)
abstract class MinecraftServerMixin {
    /// Changes the numbers shown in the multiplayer server list; fake players are already included in them.
    @ModifyReturnValue(method = "buildPlayerStatus", at = @At("RETURN"))
    private ServerStatus.Players fakeplayers$adjustCounts(ServerStatus.Players players) {
        return FakePlayersMod.config().counts.apply(players);
    }

    /// Dedicated servers pause while they are empty, during which nobody fake could join either.
    @ModifyExpressionValue(
        method = "tickServer",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/server/players/PlayerList;getPlayerCount()I")
    )
    private int fakeplayers$stayAwake(int playerCount) {
        BotManager manager = FakePlayersMod.manager();
        return playerCount == 0 && manager != null && manager.needsTicking() ? 1 : playerCount;
    }
}
