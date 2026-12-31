package dev.goonerserver.fakeplayers.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.goonerserver.fakeplayers.VirtualConnection;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ServerGamePacketListenerImpl.class)
abstract class ServerGamePacketListenerImplMixin {
    @Shadow
    public abstract void resetPosition();

    /// Vanilla undoes any movement made while ticking a player, as only their client may move them. A fake player's
    /// movement is kept instead, followed by the bookkeeping that a movement packet would have caused.
    @WrapOperation(
        method = "tickPlayer",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;absSnapTo(DDDFF)V")
    )
    private void fakeplayers$keepMovement(ServerPlayer player, double x, double y, double z, float yRot, float xRot, Operation<Void> original) {
        if (!VirtualConnection.isFake(player)) {
            original.call(player, x, y, z, yRot, xRot);
            return;
        }

        if (!player.isRemoved()) {
            Vec3 moved = player.position().subtract(x, y, z);
            boolean teleported = moved.lengthSqr() > 100.0;
            player.setKnownMovement(teleported ? Vec3.ZERO : moved);
            if (!teleported) {
                player.checkMovementStatistics(moved.x, moved.y, moved.z);
            }
            if (player.onGround()) {
                player.tryResetCurrentImpulseContext();
            }
            player.level().getChunkSource().move(player);
        }
        this.resetPosition();
    }
}
