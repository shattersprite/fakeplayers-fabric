package dev.goonerserver.fakeplayers;

import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.network.protocol.common.ClientboundResourcePackPushPacket;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.network.protocol.common.ServerboundResourcePackPacket;
import net.minecraft.network.protocol.game.ClientboundChunkBatchFinishedPacket;
import net.minecraft.network.protocol.game.ClientboundDisguisedChatPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerChatPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundChunkBatchReceivedPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

/// The network connection of a fake player. Nothing is sent anywhere; instead, this answers the few packets that a
/// server expects a reply to, in the way (and after the delay) that a real client would.
public final class VirtualConnection extends Connection {
    private static final ScheduledExecutorService LATENCY = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "Fake Player Latency");
        thread.setDaemon(true);
        return thread;
    });

    private final EmbeddedChannel embedded;
    private final InetSocketAddress remoteAddress;
    private final Bot bot;
    /// Replies that have to be handled on the server thread, which happens at the start of the next tick
    private final Queue<Consumer<ServerGamePacketListenerImpl>> replies = new ConcurrentLinkedQueue<>();

    VirtualConnection(Bot bot, InetSocketAddress remoteAddress) {
        super(PacketFlow.SERVERBOUND);
        this.bot = bot;
        this.remoteAddress = remoteAddress;
        this.embedded = new EmbeddedChannel(this);
    }

    public static boolean isFake(@Nullable Player player) {
        return player instanceof ServerPlayer serverPlayer
            && serverPlayer.connection != null
            && serverPlayer.connection.connection instanceof VirtualConnection;
    }

    public @Nullable ServerGamePacketListenerImpl listener() {
        return this.getPacketListener() instanceof ServerGamePacketListenerImpl listener ? listener : null;
    }

    @Override
    public <T extends PacketListener> void setupInboundProtocol(ProtocolInfo<T> protocol, T packetListener) {
        super.setupInboundProtocol(protocol, packetListener);
        this.embedded.releaseOutbound();
    }

    @Override
    public void send(Packet<?> packet, @Nullable ChannelFutureListener sendListener, boolean flush) {
        if (!this.isConnected()) {
            return;
        }
        this.receive(packet);
        if (sendListener != null) {
            try {
                sendListener.operationComplete(this.embedded.newSucceededFuture());
            } catch (Exception e) {
                FakePlayersMod.LOGGER.warn("Failed to complete a packet sent to {}", this.bot.name(), e);
            }
        }
    }

    /// Runs on whichever thread sent the packet
    private void receive(Packet<?> packet) {
        switch (packet) {
            case ClientboundKeepAlivePacket keepAlive -> this.answerKeepAlive(keepAlive.getId());
            case ClientboundPingPacket ping ->
                this.replies.add(listener -> listener.handlePong(new ServerboundPongPacket(ping.getId())));
            case ClientboundPlayerPositionPacket position -> this.replies.add(listener -> {
                ServerPlayer player = listener.getPlayer();
                // before the first tick, this would otherwise seem like a sudden move from 0, 0, 0
                listener.resetPosition();
                listener.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(
                    position.id(), player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot()
                ));
                this.bot.brain().onTeleported(player);
            });
            case ClientboundSetEntityMotionPacket motion -> this.replies.add(listener -> {
                // the server leaves applying the knockback of attacks to the client
                if (listener.getPlayer().getId() == motion.id()) {
                    listener.getPlayer().setDeltaMovement(motion.movement());
                }
            });
            case ClientboundChunkBatchFinishedPacket _ ->
                this.replies.add(listener -> listener.handleChunkBatchReceived(new ServerboundChunkBatchReceivedPacket(64.0F)));
            case ClientboundLoginPacket _ -> this.replies.add(_ -> this.bot.brain().onWorldLoading());
            case ClientboundRespawnPacket _ -> this.replies.add(_ -> this.bot.brain().onWorldLoading());
            case ClientboundResourcePackPushPacket pack -> this.replies.add(listener -> {
                listener.handleResourcePackResponse(new ServerboundResourcePackPacket(pack.id(), ServerboundResourcePackPacket.Action.ACCEPTED));
                listener.handleResourcePackResponse(new ServerboundResourcePackPacket(pack.id(), ServerboundResourcePackPacket.Action.DOWNLOADED));
                listener.handleResourcePackResponse(new ServerboundResourcePackPacket(pack.id(), ServerboundResourcePackPacket.Action.SUCCESSFULLY_LOADED));
            });
            case ClientboundPlayerChatPacket chat when chat.chatType().chatType().is(ChatType.MSG_COMMAND_INCOMING) ->
                this.replies.add(listener -> {
                    ServerPlayer sender = listener.getPlayer().level().getServer().getPlayerList().getPlayer(chat.sender());
                    if (sender != null) {
                        this.bot.manager().chat().onWhisper(this.bot, sender, chat.body().content());
                    }
                });
            // whispers arrive like this instead when they aren't signed, such as on offline mode servers
            case ClientboundDisguisedChatPacket chat when chat.chatType().chatType().is(ChatType.MSG_COMMAND_INCOMING) ->
                this.replies.add(listener -> {
                    String name = chat.chatType().name().getString();
                    for (ServerPlayer sender : listener.getPlayer().level().getServer().getPlayerList().getPlayers()) {
                        if (sender.getDisplayName().getString().equals(name)) {
                            this.bot.manager().chat().onWhisper(this.bot, sender, chat.message().getString());
                            break;
                        }
                    }
                });
            default -> {
            }
        }
    }

    /// The server measures the latency of a player by how long this takes, so the ping shown to everyone is a real
    /// measurement. As with a real client, the answer is handled right away instead of on the next tick.
    private void answerKeepAlive(long id) {
        LATENCY.schedule(() -> {
            ServerGamePacketListenerImpl listener = this.listener();
            if (listener != null && this.isConnected()) {
                listener.handleKeepAlive(new ServerboundKeepAlivePacket(id));
            }
        }, samplePing(this.bot.record().ping), TimeUnit.MILLISECONDS);
    }

    /// Adds some jitter to a base ping, along with the occasional lag spike
    static int samplePing(int base) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        double ping = base + random.nextGaussian() * Math.max(2.0, base * 0.06);
        if (random.nextInt(25) == 0) {
            ping += random.nextInt(40, 220);
        }
        return Math.max(1, (int) ping);
    }

    @Override
    public void tick() {
        for (int remaining = this.replies.size(); remaining > 0 && this.isConnected(); remaining--) {
            Consumer<ServerGamePacketListenerImpl> reply = this.replies.poll();
            ServerGamePacketListenerImpl listener = this.listener();
            if (reply != null && listener != null) {
                reply.accept(listener);
            }
        }

        ServerGamePacketListenerImpl listener = this.listener();
        if (listener != null && this.isConnected()) {
            this.bot.brain().tick(listener);
        }
        super.tick();
    }

    @Override
    public SocketAddress getRemoteAddress() {
        return this.remoteAddress;
    }

    @Override
    public String getLoggableAddress(boolean logIps) {
        return logIps ? this.remoteAddress.toString() : "IP hidden";
    }
}
