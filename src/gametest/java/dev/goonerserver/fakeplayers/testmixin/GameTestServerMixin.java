package dev.goonerserver.fakeplayers.testmixin;

import net.minecraft.gametest.framework.GameTestServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GameTestServer.class)
abstract class GameTestServerMixin {
    /// Test servers only have a single slot by default
    @Inject(method = "getMaxPlayers", at = @At("HEAD"), cancellable = true)
    private void allowMorePlayers(CallbackInfoReturnable<Integer> cir) {
        cir.setReturnValue(50);
    }
}
