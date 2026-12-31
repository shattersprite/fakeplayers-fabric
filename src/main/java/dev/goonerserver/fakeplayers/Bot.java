package dev.goonerserver.fakeplayers;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.jspecify.annotations.Nullable;

/// A fake player who is online. The player itself is a regular [ServerPlayer], which gets replaced on every respawn,
/// so always go through [#player()] instead of holding on to it.
public final class Bot {
    private final BotManager manager;
    private final BotRecord record;
    private final VirtualConnection connection;
    private final BotBrain brain;

    Bot(BotManager manager, BotRecord record) {
        this.manager = manager;
        this.record = record;
        this.brain = new BotBrain(this);
        this.connection = new VirtualConnection(this, createAddress(record.uuid));
    }

    /// Every fake player gets an address of their own, so that banning the IP of one doesn't affect anyone else. These
    /// are from 198.18.0.0/15, which is reserved for testing and so never belongs to an actual person.
    private static InetSocketAddress createAddress(UUID uuid) {
        int hash = uuid.hashCode();
        byte[] address = {(byte) 198, (byte) (18 + (hash >>> 16 & 1)), (byte) (hash >>> 8), (byte) hash};
        try {
            return new InetSocketAddress(InetAddress.getByAddress(address), ThreadLocalRandom.current().nextInt(49152, 65536));
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e); // only thrown for arrays of the wrong length
        }
    }

    public @Nullable ServerPlayer player() {
        ServerGamePacketListenerImpl listener = this.connection.listener();
        return listener != null && this.connection.isConnected() ? listener.getPlayer() : null;
    }

    public String name() {
        return this.record.name;
    }

    public UUID uuid() {
        return this.record.uuid;
    }

    public BotManager manager() {
        return this.manager;
    }

    public BotRecord record() {
        return this.record;
    }

    public VirtualConnection connection() {
        return this.connection;
    }

    public BotBrain brain() {
        return this.brain;
    }
}
