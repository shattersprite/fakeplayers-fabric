package dev.goonerserver.fakeplayers;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.protocol.status.ServerStatus;

/// Settings stored in `config/fakeplayers.json`
public final class ModConfig {
    static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /// Account names that automatic population may pick from, in addition to anyone added by command
    public List<String> roster = new ArrayList<>();
    public Population population = new Population();
    public Counts counts = new Counts();
    public Behavior behavior = new Behavior();
    public Ai ai = new Ai();

    public int minPing = 24;
    public int maxPing = 160;
    /// How far fake players load chunks. Kept low, as every one of them costs as much as a real player would
    public int viewDistance = 4;
    /// Slots that fake players always leave open for real ones
    public int reservedSlots = 2;
    public boolean countForSleep = false;
    /// Allows adding accounts that have already played here, who then share their inventory with the fake player
    public boolean allowExistingPlayerData = false;

    public static final class Population {
        public boolean enabled = false;
        public int min = 2;
        public int max = 6;
    }

    /// Only affects the server list; everything in game always shows who is actually there
    public static final class Counts {
        public int extraOnline = 0;
        /// 0 keeps the real maximum
        public int maxOverride = 0;

        public ServerStatus.Players apply(ServerStatus.Players players) {
            if (this.extraOnline == 0 && this.maxOverride <= 0) {
                return players;
            }
            int online = Math.max(0, players.online() + this.extraOnline);
            int max = this.maxOverride > 0 ? this.maxOverride : players.max();
            return new ServerStatus.Players(max, online, players.sample());
        }
    }

    public static final class Behavior {
        public boolean move = true;
        public int wanderRadius = 16;
        public boolean fightMobs = true;
        public boolean fightBackAgainstPlayers = true;
    }

    public static final class Ai {
        public boolean enabled = true;
        /// `gemini`, `nvidia` or `custom`
        public String provider = "gemini";
        /// The FAKEPLAYERS_API_KEY environment variable is used instead if it is set
        public String apiKey = "";
        /// Empty uses the default model of the provider
        public String model = "";
        /// Only for the `custom` provider: the base URL of any OpenAI compatible API
        public String baseUrl = "";
        /// Empty leaves this up to the model
        public String reasoningEffort = "low";
        public int maxTokens = 1024;
        public String serverDescription = "a friendly survival server";
        public double replyChance = 0.4;
        public double botReplyChance = 0.15;
        public int minIdleMinutes = 4;
        public int maxIdleMinutes = 15;
        public int minSecondsBetweenRequests = 4;
        public int maxRequestsPerHour = 120;
        /// Used for greetings when no API key is set
        public List<String> greetings = new ArrayList<>(List.of("hey", "yo", "hi", "hello", "wb", "heyy"));
    }

    static ModConfig load(Path file) {
        ModConfig config = null;
        if (Files.exists(file)) {
            try {
                config = GSON.fromJson(Files.readString(file), ModConfig.class);
            } catch (IOException | RuntimeException e) {
                // deliberately not saved, as that would throw away the user's file
                FakePlayersMod.LOGGER.error("Could not read {}, using the defaults until it is fixed", file, e);
                return new ModConfig();
            }
        }
        if (config == null) {
            config = new ModConfig();
        }
        config.sanitize();
        config.save(file);
        return config;
    }

    private void sanitize() {
        if (this.roster == null) this.roster = new ArrayList<>();
        if (this.population == null) this.population = new Population();
        if (this.counts == null) this.counts = new Counts();
        if (this.behavior == null) this.behavior = new Behavior();
        if (this.ai == null) this.ai = new Ai();
        if (this.ai.greetings == null) this.ai.greetings = new ArrayList<>();
        this.minPing = Math.clamp(this.minPing, 1, 5000);
        this.maxPing = Math.clamp(this.maxPing, this.minPing, 5000);
        this.viewDistance = Math.clamp(this.viewDistance, 2, 32);
        this.population.min = Math.max(0, this.population.min);
        this.population.max = Math.max(this.population.min, this.population.max);
        this.ai.minIdleMinutes = Math.max(1, this.ai.minIdleMinutes);
        this.ai.maxIdleMinutes = Math.max(this.ai.minIdleMinutes, this.ai.maxIdleMinutes);
    }

    void save(Path file) {
        writeAtomically(file, GSON.toJson(this));
    }

    static void writeAtomically(Path file, String content) {
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(temp, content);
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            FakePlayersMod.LOGGER.error("Could not save {}", file, e);
        }
    }
}
