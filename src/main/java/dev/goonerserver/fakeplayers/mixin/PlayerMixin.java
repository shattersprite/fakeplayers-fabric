package dev.goonerserver.fakeplayers.mixin;

import dev.goonerserver.fakeplayers.VirtualConnection;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Player.class)
abstract class PlayerMixin {
    /// There is no client to simulate a fake player's movement, so the server has to do it.
    @Inject(method = "isClientAuthoritative", at = @At("HEAD"), cancellable = true)
    private void fakeplayers$simulateOnServer(CallbackInfoReturnable<Boolean> cir) {
        if (VirtualConnection.isFake((Player) (Object) this)) {
            cir.setReturnValue(false);
        }
    }
}
