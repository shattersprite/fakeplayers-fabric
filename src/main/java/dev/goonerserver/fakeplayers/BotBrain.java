package dev.goonerserver.fakeplayers;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.game.ServerboundAttackPacket;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/// Decides what a fake player does. Wherever possible this goes through the same packet handlers as the input of an
/// actual client, so that the rules of the server (and any mods hooking into them) apply as usual.
public final class BotBrain {
    private static final double SIGHT = 12.0;

    private final Bot bot;
    private final ThreadLocalRandom random = ThreadLocalRandom.current();

    private int respawnDelay = -1;
    private int loadingDelay = -1;

    /// Where they wander around, which is wherever they last joined, respawned or were teleported to
    private @Nullable Vec3 anchor;
    private @Nullable Vec3 destination;
    private double closestDistance;
    private int ticksWithoutProgress;
    private int ticksUntilDecision = 40;

    private @Nullable UUID following;
    private @Nullable LivingEntity watching;
    private @Nullable LivingEntity enemy;
    private int enemyTimeout;
    private int attackDelay;

    private float wantedYRot;
    private float wantedXRot;
    private boolean forward;
    private boolean sprint;
    private boolean jump;
    private int sneakTicks;

    BotBrain(Bot bot) {
        this.bot = bot;
    }

    // --- events

    void onWorldLoading() {
        this.loadingDelay = this.random.nextInt(8, 30);
    }

    void onTeleported(ServerPlayer player) {
        // small corrections by the server aren't teleports
        if (this.anchor == null || this.anchor.distanceToSqr(player.position()) > 9.0) {
            this.anchor = player.position();
            this.destination = null;
            this.ticksUntilDecision = this.random.nextInt(20, 60);
        }
        this.wantedYRot = player.getYRot();
        this.wantedXRot = player.getXRot();
    }

    public void follow(@Nullable ServerPlayer player) {
        this.following = player == null ? null : player.getUUID();
        this.destination = null;
    }

    /// Makes them look at someone, such as whoever they're talking to
    void watch(LivingEntity entity, int ticks) {
        this.watching = entity;
        this.destination = null;
        this.ticksUntilDecision = Math.max(this.ticksUntilDecision, ticks);
    }

    // --- ticking

    void tick(ServerGamePacketListenerImpl listener) {
        ServerPlayer player = listener.getPlayer();
        if (player.isDeadOrDying() || player.wonGame) {
            this.tickRespawn(listener);
            return;
        }
        if (this.loadingDelay >= 0 && --this.loadingDelay < 0) {
            listener.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
        }
        // only actual input counts as activity to vanilla, but someone looking around isn't idling
        player.resetLastActionTime();
        if (!listener.hasClientLoaded() || player.isSpectator() || player.isSleeping()) {
            this.stopMoving();
            this.applyInput(listener, player);
            return;
        }
        if (this.anchor == null) {
            this.onTeleported(player);
        }

        this.stopMoving();
        boolean mayMove = FakePlayersMod.config().behavior.move && !this.bot.record().still;
        this.tickEnemy(listener, player);
        if (this.enemy != null) {
            this.fight(listener, player, this.enemy, mayMove);
        } else if (!this.eat(listener, player)) {
            this.relax(player, mayMove);
        }
        if (player.isInWater() || player.isInLava()) {
            this.jump = true;
        }
        this.turnHead(player);
        this.applyInput(listener, player);
    }

    private void tickRespawn(ServerGamePacketListenerImpl listener) {
        if (this.respawnDelay < 0) {
            this.respawnDelay = this.random.nextInt(25, 110);
            this.enemy = null;
            this.watching = null;
            this.destination = null;
            this.anchor = null;
        } else if (--this.respawnDelay < 0) {
            listener.handleClientCommand(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
        }
    }

    // --- calm behavior

    private void relax(ServerPlayer player, boolean mayMove) {
        ServerPlayer leader = this.following == null ? null : player.level().getServer().getPlayerList().getPlayer(this.following);
        if (leader != null && leader != player && leader.level() == player.level()) {
            this.lookAt(player, leader.getEyePosition());
            double distance = player.distanceTo(leader);
            if (mayMove && distance > 3.5) {
                this.walkTowards(player, leader.position(), distance > 8.0);
            }
            this.anchor = player.position();
            return;
        }

        if (this.destination != null && mayMove) {
            if (!this.continueWalking(player, this.destination)) {
                this.destination = null;
                this.ticksUntilDecision = this.random.nextInt(20, 200);
            }
            return;
        }

        if (this.watching != null) {
            if (this.watching.isRemoved() || this.watching.level() != player.level() || player.distanceTo(this.watching) > SIGHT * 1.5) {
                this.watching = null;
            } else {
                this.lookAt(player, this.watching.getEyePosition());
            }
        }

        if (--this.ticksUntilDecision <= 0) {
            this.decide(player, mayMove);
        }
    }

    private void decide(ServerPlayer player, boolean mayMove) {
        this.watching = null;
        this.ticksUntilDecision = this.random.nextInt(30, 160);
        int roll = this.random.nextInt(100);
        if (mayMove && roll < 45) {
            this.destination = this.pickDestination(player);
            this.closestDistance = Double.MAX_VALUE;
            this.ticksWithoutProgress = 0;
        } else if (roll < 65) {
            Player nearby = player.level().getNearestPlayer(player, SIGHT);
            if (nearby != null) {
                this.watching = nearby;
                // crouching at someone is how players say hi
                if (this.random.nextInt(4) == 0) {
                    this.sneakTicks = this.random.nextInt(12, 30);
                }
            }
        } else if (roll < 90) {
            this.wantedYRot = player.getYRot() + this.random.nextFloat(-110.0F, 110.0F);
            this.wantedXRot = this.random.nextFloat(-20.0F, 35.0F);
        } else if (roll < 94 && mayMove) {
            this.jump = true;
        } else {
            // away from the keyboard for a bit
            this.ticksUntilDecision = this.random.nextInt(200, 1200);
        }
    }

    private @Nullable Vec3 pickDestination(ServerPlayer player) {
        double radius = FakePlayersMod.config().behavior.wanderRadius;
        Vec3 center = this.anchor != null ? this.anchor : player.position();
        double angle = this.random.nextDouble(Math.PI * 2.0);
        double distance = radius * Math.sqrt(this.random.nextDouble());
        return new Vec3(center.x + Math.cos(angle) * distance, center.y, center.z + Math.sin(angle) * distance);
    }

    // --- walking

    /// @return `false` once the destination has either been reached, or can't be
    private boolean continueWalking(ServerPlayer player, Vec3 target) {
        double distance = target.subtract(player.position()).horizontalDistance();
        if (distance < 1.0) {
            return false;
        }
        if (distance < this.closestDistance - 0.1) {
            this.closestDistance = distance;
            this.ticksWithoutProgress = 0;
        } else if (++this.ticksWithoutProgress > 40) {
            return false;
        }
        this.lookAt(player, new Vec3(target.x, player.getEyeY() - 0.4, target.z));
        return this.walkTowards(player, target, distance > 10.0 && player.getFoodData().getFoodLevel() > 6);
    }

    /// @return `false` if walking there would be dangerous
    private boolean walkTowards(ServerPlayer player, Vec3 target, boolean run) {
        Vec3 direction = target.subtract(player.position()).multiply(1.0, 0.0, 1.0);
        if (direction.lengthSqr() < 1.0E-4) {
            return true;
        }
        direction = direction.normalize();
        this.wantedYRot = yRotOf(direction);
        // turn around on the spot before setting off, instead of walking in an arc
        if (Math.abs(Mth.wrapDegrees(this.wantedYRot - player.getYRot())) > 50.0F) {
            return true;
        }
        if (player.onGround() && (!isSafe(player, direction, 0.8) || !isSafe(player, direction, run ? 2.0 : 1.4))) {
            return false;
        }
        this.forward = true;
        this.sprint = run;
        if (player.horizontalCollision && player.onGround()) {
            this.jump = true;
        }
        return true;
    }

    private static boolean isSafe(ServerPlayer player, Vec3 direction, double distance) {
        BlockPos.MutableBlockPos pos = BlockPos.containing(player.position().add(direction.scale(distance)).add(0.0, 1.0, 0.0)).mutable();
        for (int i = 0; i < 5; i++) {
            BlockState state = player.level().getBlockState(pos);
            if (state.getFluidState().is(FluidTags.LAVA) || state.is(BlockTags.FIRE) || state.is(BlockTags.CAMPFIRES)
                || state.is(Blocks.CACTUS) || state.is(Blocks.MAGMA_BLOCK) || state.is(Blocks.SWEET_BERRY_BUSH)
                || state.is(Blocks.POWDER_SNOW) || state.is(Blocks.WITHER_ROSE)) {
                return false;
            }
            if (state.getFluidState().is(FluidTags.WATER) || !state.getCollisionShape(player.level(), pos).isEmpty()) {
                return true;
            }
            pos.move(0, -1, 0);
        }
        return false; // a drop that would hurt
    }

    // --- fighting

    private void tickEnemy(ServerGamePacketListenerImpl listener, ServerPlayer player) {
        ModConfig.Behavior behavior = FakePlayersMod.config().behavior;
        if (this.enemy != null) {
            boolean gone = !this.enemy.isAlive() || this.enemy.level() != player.level() || player.distanceTo(this.enemy) > SIGHT * 1.5
                || this.enemy instanceof Player other && (other.isCreative() || other.isSpectator());
            if (gone || --this.enemyTimeout <= 0) {
                this.enemy = null;
            }
        }

        LivingEntity attacker = player.getLastHurtByMob();
        if (attacker != null && attacker != player && attacker.isAlive() && attacker != this.enemy
            && player.tickCount - player.getLastHurtByMobTimestamp() < 5
            && (attacker instanceof Player other ? behavior.fightBackAgainstPlayers && !other.isCreative() : behavior.fightMobs)) {
            this.engage(listener, player, attacker, 200);
        } else if (this.enemy == null && behavior.fightMobs && player.tickCount % 10 == 0) {
            List<LivingEntity> hostile = player.level().getEntitiesOfClass(LivingEntity.class, player.getBoundingBox().inflate(6.0, 3.0, 6.0),
                entity -> entity instanceof Enemy && entity.isAlive() && player.hasLineOfSight(entity));
            if (!hostile.isEmpty()) {
                this.engage(listener, player, hostile.getFirst(), 200);
            }
        }
    }

    private void engage(ServerGamePacketListenerImpl listener, ServerPlayer player, LivingEntity target, int timeout) {
        this.enemy = target;
        this.enemyTimeout = timeout;
        this.attackDelay = this.random.nextInt(4, 14); // reaction time
        this.destination = null;
        if (!player.isUsingItem()) {
            for (int slot = 0; slot < Inventory.getSelectionSize(); slot++) {
                ItemStack stack = player.getInventory().getItem(slot);
                if (stack.is(ItemTags.SWORDS) || stack.is(ItemTags.AXES)) {
                    this.selectSlot(listener, player, slot);
                    break;
                }
            }
        }
    }

    private void fight(ServerGamePacketListenerImpl listener, ServerPlayer player, LivingEntity target, boolean mayMove) {
        double distance = player.distanceTo(target);
        if (mayMove && player.getHealth() <= 6.0F) {
            Vec3 away = player.position().subtract(target.position()).multiply(1.0, 0.0, 1.0);
            if (away.lengthSqr() > 1.0E-4) {
                this.wantedXRot = 0.0F;
                this.walkTowards(player, player.position().add(away.normalize().scale(4.0)), true);
            }
            return;
        }

        if (mayMove && distance > 2.4) {
            this.walkTowards(player, target.position(), distance > 5.0);
        }
        this.lookAt(player, target.getEyePosition().add(0.0, -0.3, 0.0));
        if (this.attackDelay > 0) {
            this.attackDelay--;
        } else if (distance < 3.2 && player.getAttackStrengthScale(0.5F) >= 0.95F && player.hasLineOfSight(target)
            && Math.abs(Mth.wrapDegrees(this.wantedYRot - player.getYRot())) < 25.0F) {
            listener.handleAttack(new ServerboundAttackPacket(target.getId()));
            listener.handlePunch(ServerboundPunchPacket.INSTANCE);
            this.attackDelay = this.random.nextInt(0, 6);
        }
    }

    // --- eating

    private boolean eat(ServerGamePacketListenerImpl listener, ServerPlayer player) {
        if (player.isUsingItem()) {
            return true;
        }
        int food = player.getFoodData().getFoodLevel();
        if (food > 14 && !(food < 20 && player.getHealth() < player.getMaxHealth() * 0.6F) || player.tickCount % 20 != 0) {
            return false;
        }
        for (int slot = 0; slot < Inventory.getSelectionSize(); slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (stack.has(DataComponents.FOOD) && stack.has(DataComponents.CONSUMABLE)) {
                this.selectSlot(listener, player, slot);
                listener.handleUseItem(new ServerboundUseItemPacket(InteractionHand.MAIN_HAND, 0, player.getYRot(), player.getXRot()));
                return player.isUsingItem();
            }
        }
        return false;
    }

    private void selectSlot(ServerGamePacketListenerImpl listener, ServerPlayer player, int slot) {
        if (player.getInventory().getSelectedSlot() != slot) {
            listener.handleSetCarriedItem(new ServerboundSetCarriedItemPacket(slot));
        }
    }

    // --- input

    private void stopMoving() {
        this.forward = false;
        this.sprint = false;
        this.jump = false;
    }

    private void lookAt(ServerPlayer player, Vec3 target) {
        Vec3 offset = target.subtract(player.getEyePosition());
        if (offset.horizontalDistanceSqr() > 1.0E-4) {
            this.wantedYRot = yRotOf(offset);
        }
        this.wantedXRot = (float) -(Mth.atan2(offset.y, offset.horizontalDistance()) * Mth.RAD_TO_DEG);
    }

    private static float yRotOf(Vec3 direction) {
        return (float) (Mth.atan2(direction.z, direction.x) * Mth.RAD_TO_DEG) - 90.0F;
    }

    /// Moves quickly at first and then slows down, the way a mouse does
    private void turnHead(ServerPlayer player) {
        float maxTurn = this.enemy != null ? 45.0F : 22.0F;
        float yDelta = Mth.wrapDegrees(this.wantedYRot - player.getYRot());
        float xDelta = Mth.clamp(this.wantedXRot, -90.0F, 90.0F) - player.getXRot();
        player.setYRot(player.getYRot() + Mth.clamp(yDelta * 0.35F, -maxTurn, maxTurn));
        player.setXRot(player.getXRot() + Mth.clamp(xDelta * 0.35F, -maxTurn, maxTurn));
        player.setYHeadRot(player.getYRot());
    }

    private void applyInput(ServerGamePacketListenerImpl listener, ServerPlayer player) {
        boolean sneak = this.sneakTicks > 0 && --this.sneakTicks / 4 % 2 == 0;
        Input input = new Input(this.forward, false, false, false, this.jump, sneak, this.sprint);
        if (!input.equals(player.getLastClientInput())) {
            listener.handlePlayerInput(new ServerboundPlayerInputPacket(input));
        }
        if (player.isSprinting() != (this.sprint && this.forward)) {
            player.setSprinting(this.sprint && this.forward);
        }

        float speed = this.forward ? 1.0F : 0.0F;
        if (sneak) {
            speed *= 0.3F;
        }
        if (player.isUsingItem()) {
            speed *= 0.2F;
        }
        player.zza = speed;
        player.xxa = 0.0F;
        player.setJumping(this.jump);
    }
}
