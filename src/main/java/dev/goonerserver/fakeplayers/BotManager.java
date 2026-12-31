package dev.goonerserver.fakeplayers;

import com.google.gson.reflect.TypeToken;
import com.mojang.authlib.GameProfile;
import java.io.IOException;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ParticleStatus;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.config.PrepareSpawnTask;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import net.minecraft.util.StringUtil;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.level.storage.LevelResource;
import org.jspecify.annotations.Nullable;

/// Keeps track of every fake player of a server
///
/// @apiNote Unless noted otherwise, only use this from the server thread
public final class BotManager {
    private static final String FILE_NAME = "fakeplayers.json";
    /// All skin layers and the cape
    private static final int ALL_MODEL_PARTS = 0x7F;

    private final MinecraftServer server;
    private final Path file;
    private final ChatDirector chat;
    private final Map<UUID, BotRecord> records = new LinkedHashMap<>();
    private final Map<UUID, Bot> online = new LinkedHashMap<>();
    private final List<PendingJoin> joining = new ArrayList<>();
    /// Names whose profile is currently being looked up
    private final Set<String> lookups = new HashSet<>();
    private final List<DelayedTask> delayedTasks = new ArrayList<>();
    private boolean stopping;
    private int populationTarget = -1;
    private int ticksUntilPopulationCheck = 200;
    private int ticksUntilNewTarget;

    BotManager(MinecraftServer server) {
        this.server = server;
        this.file = server.getWorldPath(LevelResource.ROOT).resolve(FILE_NAME);
        this.chat = new ChatDirector(this);
        this.load();
    }

    public MinecraftServer server() {
        return this.server;
    }

    public ChatDirector chat() {
        return this.chat;
    }

    public Collection<Bot> online() {
        return Collections.unmodifiableCollection(this.online.values());
    }

    public Collection<BotRecord> records() {
        return Collections.unmodifiableCollection(this.records.values());
    }

    public @Nullable Bot byName(String name) {
        for (Bot bot : this.online.values()) {
            if (bot.name().equalsIgnoreCase(name)) {
                return bot;
            }
        }
        return null;
    }

    public @Nullable Bot get(ServerPlayer player) {
        return this.online.get(player.getUUID());
    }

    /// Runs a task on the server thread after a number of ticks
    void later(int ticks, Runnable task) {
        this.delayedTasks.add(new DelayedTask(this.server.getTickCount() + ticks, task));
    }

    // --- lifecycle

    /// Servers stop ticking while nobody is online, which would also keep fake players from ever joining
    public boolean needsTicking() {
        return !this.stopping && (!this.joining.isEmpty() || !this.lookups.isEmpty() || !this.delayedTasks.isEmpty()
            || FakePlayersMod.config().population.enabled && FakePlayersMod.config().population.max > 0);
    }

    void start() {
        int delay = 40;
        for (BotRecord record : this.records.values()) {
            if (record.online) {
                record.online = false;
                this.later(delay, () -> this.join(record.name).whenComplete((_, error) -> {
                    if (error != null) {
                        FakePlayersMod.LOGGER.warn("{} could not rejoin: {}", record.name, describe(error));
                    }
                }));
                delay += ThreadLocalRandom.current().nextInt(30, 160);
            }
        }
    }

    void stop() {
        // everyone is about to be disconnected, but should be back once the server is
        this.stopping = true;
        this.save();
    }

    void tick() {
        this.runDelayedTasks();
        this.tickJoining();

        for (Bot bot : List.copyOf(this.online.values())) {
            if (bot.connection().isConnected()) {
                try {
                    bot.connection().tick();
                } catch (Exception e) {
                    FakePlayersMod.LOGGER.error("Removing {} as they could not be ticked", bot.name(), e);
                    bot.connection().disconnect(Component.literal("Internal server error"));
                }
            }
            if (!bot.connection().isConnected()) {
                bot.connection().tick(); // lets vanilla handle the disconnection, if it hasn't yet
                this.onDisconnected(bot);
            }
        }

        if (--this.ticksUntilPopulationCheck <= 0) {
            this.ticksUntilPopulationCheck = ThreadLocalRandom.current().nextInt(20 * 20, 20 * 120);
            this.updatePopulation();
        }
        if (this.server.getTickCount() % 40 == 0) {
            this.makeRoom();
        }
        this.chat.tick();
    }

    private void runDelayedTasks() {
        List<Runnable> due = new ArrayList<>();
        this.delayedTasks.removeIf(task -> {
            if (this.server.getTickCount() >= task.tick) {
                due.add(task.action);
                return true;
            }
            return false;
        });
        due.forEach(Runnable::run);
    }

    private void onDisconnected(Bot bot) {
        this.online.remove(bot.uuid());
        BotRecord record = bot.record();
        if (this.stopping) {
            record.online = true;
            return;
        }
        // anyone still marked as online didn't leave by themselves, but was kicked
        if (record.online) {
            record.online = false;
            record.dismissed = true;
        }
        this.save();
    }

    // --- joining and leaving

    /// Makes a fake player join, looking up their account first if necessary
    ///
    /// @return completes once they are in the world, or fails with a message as to why they couldn't join
    public CompletableFuture<Bot> join(String name) {
        if (!StringUtil.isValidPlayerName(name)) {
            return failure("'" + name + "' is not a valid player name");
        }
        if (this.isJoiningOrOnline(name)) {
            return failure(name + " is already online");
        }

        String key = name.toLowerCase(Locale.ROOT);
        this.lookups.add(key);
        return ProfileLookup.find(name).handleAsync((profile, error) -> {
            this.lookups.remove(key);
            if (error != null) {
                // Mojang being unreachable shouldn't matter for anyone who has been here before
                BotRecord known = this.findRecord(name);
                if (known == null) {
                    throw new CompletionException(new IllegalStateException("Could not look up " + name + ": " + describe(error)));
                }
                return known.toProfile();
            }
            return profile.orElseThrow(() -> new IllegalStateException("There is no Minecraft account named " + name));
        }, this.server).thenCompose(this::join);
    }

    /// Makes a fake player join with a profile that is already known
    public CompletableFuture<Bot> join(GameProfile profile) {
        NameAndId nameAndId = new NameAndId(profile);
        if (this.stopping) {
            return failure("The server is stopping");
        }
        if (this.server.getPlayerList().getPlayer(profile.id()) != null || this.isJoiningOrOnline(profile.name())) {
            return failure(profile.name() + " is already online");
        }

        BotRecord record = this.records.get(profile.id());
        if (record == null) {
            Path playerData = this.server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(profile.id() + ".dat");
            if (Files.exists(playerData) && !FakePlayersMod.config().allowExistingPlayerData) {
                return failure(profile.name() + " has played here before, so a fake player would use (and could lose) their items."
                    + " Set allowExistingPlayerData in the config to do this anyway");
            }
            record = new BotRecord(profile, randomPing(), Personas.pick(profile.id()));
        } else {
            record.updateProfile(profile);
        }

        Bot bot = new Bot(this, record);
        Component refusal = this.refusalReason(bot, nameAndId);
        if (refusal != null) {
            return failure(profile.name() + " can't join: " + refusal.getString());
        }

        this.records.put(record.uuid, record);
        PrepareSpawnTask spawnTask = new PrepareSpawnTask(this.server, nameAndId);
        spawnTask.start(_ -> {});
        PendingJoin pending = new PendingJoin(bot, profile, spawnTask, new CompletableFuture<>());
        this.joining.add(pending);
        return pending.result;
    }

    private @Nullable Component refusalReason(Bot bot, NameAndId nameAndId) {
        int max = this.server.getMaxPlayers();
        // the reserve shouldn't make fake players impossible on tiny servers
        int limit = Math.max(1, max - FakePlayersMod.config().reservedSlots);
        if (this.server.getPlayerList().getPlayerCount() >= limit) {
            return Component.literal("the server is full (max-players is " + max + ", of which "
                + FakePlayersMod.config().reservedSlots + " are reserved for real players)");
        }
        PlayerList playerList = this.server.getPlayerList();
        SocketAddress address = bot.connection().getRemoteAddress();
        Component refusal = playerList.canPlayerLogin(address, nameAndId);
        // the whitelist is on by default, but says who may connect, and fake players are only ever added by an admin
        boolean onlyWhitelist = !playerList.isWhiteListed(nameAndId)
            && !playerList.getBans().isBanned(nameAndId) && !playerList.getIpBans().isBanned(address);
        return onlyWhitelist ? null : refusal;
    }

    private void tickJoining() {
        // joining runs the events of other mods, which could end up changing this list
        for (PendingJoin pending : List.copyOf(this.joining)) {
            Bot bot = pending.bot;
            try {
                if (!pending.spawnTask.tick()) {
                    continue;
                }
                this.joining.remove(pending);
                NameAndId nameAndId = new NameAndId(pending.profile);
                Component refusal = this.server.getPlayerList().getPlayer(nameAndId.id()) != null
                    ? Component.literal("already online")
                    : this.refusalReason(bot, nameAndId);
                if (refusal != null) {
                    pending.result.completeExceptionally(new IllegalStateException(bot.name() + " can't join: " + refusal.getString()));
                    continue;
                }

                // registered beforehand, as mods are notified of the join while the player is being placed
                this.online.put(bot.uuid(), bot);
                pending.spawnTask.spawnPlayer(bot.connection(), createCookie(pending.profile, bot.record()));
                bot.record().online = true;
                bot.record().dismissed = false;
                this.save();
                pending.result.complete(bot);
            } catch (Exception e) {
                FakePlayersMod.LOGGER.error("Could not place {} in the world", bot.name(), e);
                this.joining.remove(pending);
                this.online.remove(bot.uuid());
                bot.connection().disconnect(Component.translatable("multiplayer.disconnect.invalid_player_data"));
                pending.result.completeExceptionally(new IllegalStateException("Could not place " + bot.name() + " in the world, see the log"));
            }
        }
    }

    private static CommonListenerCookie createCookie(GameProfile profile, BotRecord record) {
        ClientInformation information = new ClientInformation(
            "en_us", FakePlayersMod.config().viewDistance, ChatVisiblity.FULL, true, ALL_MODEL_PARTS,
            HumanoidArm.RIGHT, false, true, ParticleStatus.ALL
        );
        return new CommonListenerCookie(profile, VirtualConnection.samplePing(record.ping), information, false);
    }

    /// Makes a fake player leave as if they quit the game
    ///
    /// @param dismiss whether they should stay away until explicitly added again
    public void leave(Bot bot, boolean dismiss) {
        bot.record().online = false;
        bot.record().dismissed = dismiss;
        bot.connection().disconnect(Component.translatable("multiplayer.disconnect.generic"));
        bot.connection().handleDisconnection();
        this.online.remove(bot.uuid());
        this.save();
    }

    /// Forgets a fake player entirely; their player data is kept
    public boolean forget(BotRecord record) {
        Bot bot = this.online.get(record.uuid);
        if (bot != null) {
            this.leave(bot, true);
        }
        boolean removed = this.records.remove(record.uuid) != null;
        this.save();
        return removed;
    }

    void onPlayerJoined(ServerPlayer player) {
        if (VirtualConnection.isFake(player)) {
            return;
        }
        // logging in with the same UUID already kicks the fake player, but in offline mode only the names match
        Bot impostor = this.byName(player.getGameProfile().name());
        if (impostor != null) {
            this.leave(impostor, true);
        }
        this.chat.onRealPlayerJoined(player);
    }

    private boolean isJoiningOrOnline(String name) {
        return this.byName(name) != null
            || this.lookups.contains(name.toLowerCase(Locale.ROOT))
            || this.joining.stream().anyMatch(pending -> pending.bot.name().equalsIgnoreCase(name))
            || this.server.getPlayerList().getPlayerByName(name) != null;
    }

    // --- population

    /// Leaves slots open for real players even when some of them joined after the fake ones
    private void makeRoom() {
        int limit = Math.max(1, this.server.getMaxPlayers() - FakePlayersMod.config().reservedSlots);
        if (this.server.getPlayerList().getPlayerCount() > limit && !this.online.isEmpty()) {
            this.leave(pickRandom(List.copyOf(this.online.values())), false);
        }
    }

    void resetPopulation() {
        this.populationTarget = -1;
        this.ticksUntilPopulationCheck = 20;
    }

    /// Slowly moves the number of fake players towards a target that itself changes over time, one player at a time
    private void updatePopulation() {
        ModConfig config = FakePlayersMod.config();
        if (!config.population.enabled || this.stopping) {
            return;
        }

        ThreadLocalRandom random = ThreadLocalRandom.current();
        this.ticksUntilNewTarget -= 20 * 70; // the average time between checks
        if (this.populationTarget < 0 || this.ticksUntilNewTarget <= 0) {
            this.populationTarget = random.nextInt(config.population.min, config.population.max + 1);
            this.ticksUntilNewTarget = random.nextInt(20 * 60 * 10, 20 * 60 * 35);
        }

        int current = this.online.size() + this.joining.size() + this.lookups.size();
        if (current > this.populationTarget || current == this.populationTarget && current > config.population.min && random.nextInt(12) == 0) {
            if (!this.online.isEmpty()) {
                this.leave(pickRandom(List.copyOf(this.online.values())), false);
            }
        } else if (current < this.populationTarget) {
            List<String> candidates = this.populationCandidates(config);
            if (!candidates.isEmpty()) {
                String name = pickRandom(candidates);
                this.join(name).whenComplete((_, error) -> {
                    if (error != null) {
                        FakePlayersMod.LOGGER.warn("Automatic population: {}", describe(error));
                    }
                });
            }
        }
        // catch up quickly while far away from the target
        if (Math.abs(this.populationTarget - current) > 2) {
            this.ticksUntilPopulationCheck = random.nextInt(20 * 4, 20 * 20);
        }
    }

    private List<String> populationCandidates(ModConfig config) {
        List<String> candidates = new ArrayList<>();
        for (BotRecord record : this.records.values()) {
            if (!record.dismissed && !this.isJoiningOrOnline(record.name)) {
                candidates.add(record.name);
            }
        }
        for (String name : config.roster) {
            if (this.findRecord(name) == null && !this.isJoiningOrOnline(name)) {
                candidates.add(name);
            }
        }
        return candidates;
    }

    // --- storage

    public @Nullable BotRecord findRecord(String name) {
        for (BotRecord record : this.records.values()) {
            if (record.name.equalsIgnoreCase(name)) {
                return record;
            }
        }
        return null;
    }

    private void load() {
        if (Files.notExists(this.file)) {
            return;
        }
        try {
            List<BotRecord> loaded = ModConfig.GSON.fromJson(Files.readString(this.file), new TypeToken<List<BotRecord>>() {}.getType());
            Iterator<BotRecord> iterator = loaded == null ? Collections.emptyIterator() : loaded.iterator();
            while (iterator.hasNext()) {
                BotRecord record = iterator.next();
                if (record != null && record.isValid()) {
                    this.records.put(record.uuid, record);
                }
            }
        } catch (IOException | RuntimeException e) {
            FakePlayersMod.LOGGER.error("Could not read {}", this.file, e);
            try {
                // keep the unreadable file around, as otherwise the next save would overwrite it
                Files.move(this.file, this.file.resolveSibling(FILE_NAME + ".broken-" + System.currentTimeMillis()));
            } catch (IOException moveError) {
                FakePlayersMod.LOGGER.error("Could not back up {}", this.file, moveError);
            }
        }
    }

    void save() {
        ModConfig.writeAtomically(this.file, ModConfig.GSON.toJson(this.records.values()));
    }

    // --- helpers

    /// Most players have a decent connection, with a few being further away
    static int randomPing() {
        ModConfig config = FakePlayersMod.config();
        double roll = Math.pow(ThreadLocalRandom.current().nextDouble(), 1.8);
        return config.minPing + (int) Math.round(roll * (config.maxPing - config.minPing));
    }

    static <T> T pickRandom(List<T> list) {
        return list.get(ThreadLocalRandom.current().nextInt(list.size()));
    }

    static String describe(Throwable error) {
        while (error instanceof CompletionException && error.getCause() != null) {
            error = error.getCause();
        }
        return error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName();
    }

    private static <T> CompletableFuture<T> failure(String message) {
        return CompletableFuture.failedFuture(new IllegalStateException(message));
    }

    private record PendingJoin(Bot bot, GameProfile profile, PrepareSpawnTask spawnTask, CompletableFuture<Bot> result) {
    }

    private record DelayedTask(int tick, Runnable action) {
    }
}
