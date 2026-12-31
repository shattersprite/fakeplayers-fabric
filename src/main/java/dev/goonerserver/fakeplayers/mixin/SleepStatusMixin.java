package dev.goonerserver.fakeplayers.mixin;

import dev.goonerserver.fakeplayers.FakePlayersMod;
import dev.goonerserver.fakeplayers.VirtualConnection;
import java.util.List;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.SleepStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(SleepStatus.class)
abstract class SleepStatusMixin {
    /// Fake players never go to bed, so counting them would stop everyone else from skipping the night.
    @ModifyVariable(method = "update", at = @At("HEAD"), argsOnly = true)
    private List<ServerPlayer> fakeplayers$ignoreForSleep(List<ServerPlayer> players) {
        if (FakePlayersMod.config().countForSleep) {
            return players;
        }
        return players.stream().filter(player -> !VirtualConnection.isFake(player)).toList();
    }
}
