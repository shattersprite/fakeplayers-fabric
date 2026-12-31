package dev.goonerserver.fakeplayers;

import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

public final class FakePlayerTests {
    private static final int PADDING = 30;

    // --- being a player

    @GameTest(maxTicks = 9_000, padding = PADDING, skyAccess = true)
    public void joinsWithRealAccount(GameTestHelper helper) {
        MinecraftServer server = server(helper);
        var joined = manager().join("jeb_");
        helper.succeedWhen(() -> {
            realTime();
            helper.assertTrue(joined.isDone(), "still joining");
            Bot bot = joined.join();
            ServerPlayer player = server.getPlayerList().getPlayer(UUID.fromString("853c80ef-3c37-49fd-aa49-938b674adae6"));
            helper.assertTrue(player != null && player == bot.player(), "not in the player list under their real UUID");
            helper.assertTrue(player.getClass() == ServerPlayer.class, "not a regular player");
            var textures = player.getGameProfile().properties().get("textures");
            helper.assertTrue(textures.size() == 1 && textures.iterator().next().hasSignature(), "no signed skin");
            helper.assertTrue(player.connection.latency() > 0, "no ping");
        });
    }

    @GameTest(maxTicks = 9_000, padding = PADDING, skyAccess = true)
    public void unknownAccountIsRefused(GameTestHelper helper) {
        var joined = manager().join("zq_no_such_1x9");
        helper.succeedWhen(() -> {
            realTime();
            helper.assertTrue(joined.isCompletedExceptionally(), "was not refused");
        });
    }

    @GameTest(maxTicks = 400, padding = PADDING, skyAccess = true)
    public void countsTowardsServerList(GameTestHelper helper) {
        MinecraftServer server = server(helper);
        withBot(helper, "CountBot", bot -> {
            FakePlayersMod.config().counts.extraOnline = 7;
            FakePlayersMod.config().counts.maxOverride = 500;
            server.invalidateStatus();
            helper.runAfterDelay(3, () -> {
                var players = server.getStatus().players().orElseThrow();
                FakePlayersMod.config().counts.extraOnline = 0;
                FakePlayersMod.config().counts.maxOverride = 0;
                helper.assertTrue(players.online() >= 8, "only shows " + players.online());
                helper.assertValueEqual(players.max(), 500, "maximum");
                helper.succeed();
            });
        });
    }

    @GameTest(maxTicks = 400, padding = PADDING, skyAccess = true)
    public void teleportsAndFalls(GameTestHelper helper) {
        withBot(helper, "FallBot", bot -> {
            Vec3 target = helper.absoluteVec(new Vec3(4.5, 7.5, 4.5));
            command(helper, "tp FallBot " + coordinates(target));
            helper.assertTrue(bot.player().position().distanceTo(target) < 0.01, "not teleported");
            helper.runAfterDelay(60, () -> {
                ServerPlayer player = bot.player();
                helper.assertTrue(player.onGround(), "still floating at " + player.position());
                helper.assertTrue(Math.abs(player.getY() - helper.absoluteVec(new Vec3(0, 1, 0)).y) < 0.1, "at " + player.position());
                helper.assertTrue(player.getHealth() < 20.0F, "took no fall damage");
                helper.succeed();
            });
        });
    }

    @GameTest(maxTicks = 600, padding = PADDING, skyAccess = true)
    public void diesAndRespawns(GameTestHelper helper) {
        withBot(helper, "DeathBot", bot -> {
            ServerPlayer before = bot.player();
            command(helper, "kill DeathBot");
            helper.assertTrue(before.isDeadOrDying(), "survived /kill");
            helper.succeedWhen(() -> {
                ServerPlayer after = bot.player();
                helper.assertTrue(after != null && after != before && after.isAlive(), "not respawned");
                helper.assertTrue(server(helper).getPlayerList().getPlayer(bot.uuid()) == after, "not in the player list");
                helper.assertTrue(VirtualConnection.isFake(after), "no longer recognized as fake");
            });
        });
    }

    @GameTest(maxTicks = 600, padding = PADDING, skyAccess = true)
    public void changesDimension(GameTestHelper helper) {
        ServerLevel nether = server(helper).getLevel(Level.NETHER);
        if (nether == null) {
            helper.succeed(); // not part of this test world
            return;
        }
        withBot(helper, "NetherBot", bot -> {
            nether.setBlockAndUpdate(new BlockPos(0, 99, 0), Blocks.STONE.defaultBlockState());
            command(helper, "execute in minecraft:the_nether run tp NetherBot 0.5 100 0.5");
            helper.runAfterDelay(20, () -> {
                helper.assertTrue(bot.player().level() == nether, "in " + bot.player().level().dimension());
                helper.assertFalse(bot.player().isChangingDimension(), "stuck changing dimensions");
                manager().leave(bot, true);
                helper.succeed();
            });
        });
    }

    @GameTest(maxTicks = 9_000, padding = PADDING, skyAccess = true)
    public void pingIsMeasured(GameTestHelper helper) {
        withBot(helper, "PingBot", bot -> {
            int before = bot.player().connection.latency();
            bot.record().ping = 900;
            // the first measurement happens 15 seconds after joining
            helper.succeedWhen(() -> {
                realTime();
                int after = bot.player().connection.latency();
                helper.assertTrue(after > before + 100 && after < 400, "ping went from " + before + " to " + after);
            });
        });
    }

    // --- commands and joining

    @GameTest(maxTicks = 400, padding = PADDING, skyAccess = true)
    public void keepsItemsBetweenSessions(GameTestHelper helper) {
        withBot(helper, "ItemBot", bot -> {
            command(helper, "give ItemBot minecraft:diamond 3");
            manager().leave(bot, false);
            helper.assertTrue(server(helper).getPlayerList().getPlayerByName("ItemBot") == null, "did not leave");
            var joined = manager().join(bot.record().toProfile());
            helper.succeedWhen(() -> {
                helper.assertTrue(joined.isDone(), "still joining");
                helper.assertValueEqual(joined.join().player().getInventory().countItem(Items.DIAMOND), 3, "diamonds");
            });
        });
    }

    @GameTest(maxTicks = 400, padding = PADDING, skyAccess = true)
    public void canBeKickedAndBanned(GameTestHelper helper) {
        withBot(helper, "KickBot", bot -> {
            // the same as /kick does, which only works on servers that others can connect to
            bot.player().connection.disconnect(net.minecraft.network.chat.Component.translatable("multiplayer.disconnect.kicked"));
            helper.runAfterDelay(2, () -> {
                helper.assertTrue(manager().byName("KickBot") == null, "still online");
                helper.assertTrue(server(helper).getPlayerList().getPlayer(bot.uuid()) == null, "still in the player list");
                helper.assertTrue(bot.record().dismissed, "would be brought back");

                var bans = server(helper).getPlayerList().getBans();
                var ban = new net.minecraft.server.players.UserBanListEntry(new net.minecraft.server.players.NameAndId(bot.record().toProfile()));
                bans.add(ban);
                var refused = manager().join(bot.record().toProfile());
                bans.remove(new net.minecraft.server.players.NameAndId(bot.record().toProfile()));
                helper.assertTrue(refused.isCompletedExceptionally(), "joined despite being banned");
                helper.succeed();
            });
        });
    }

    @GameTest(maxTicks = 400)
    public void refusesExistingPlayers(GameTestHelper helper) throws IOException {
        GameProfile profile = new GameProfile(UUID.randomUUID(), "RealPerson");
        Path file = server(helper).getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(profile.id() + ".dat");
        Files.createDirectories(file.getParent());
        Files.write(file, new byte[0]);
        helper.assertTrue(manager().join(profile).isCompletedExceptionally(), "took over an existing player");
        Files.delete(file);
        helper.succeed();
    }

    // --- behavior

    @GameTest(maxTicks = 800, padding = PADDING, skyAccess = true)
    public void followsPlayers(GameTestHelper helper) {
        withBot(helper, "LeaderBot", leader -> withBot(helper, "FollowBot", follower -> {
            // the area is only eight blocks wide and has walls, so start in opposite corners
            Vec3 leaderPos = helper.absoluteVec(new Vec3(7.0, 1.0, 7.0));
            Vec3 followerPos = helper.absoluteVec(new Vec3(1.0, 1.0, 1.0));
            command(helper, "tp LeaderBot " + coordinates(leaderPos));
            command(helper, "tp FollowBot " + coordinates(followerPos));
            follower.record().still = false;
            follower.brain().follow(leader.player());
            helper.succeedWhen(() -> {
                double distance = follower.player().distanceTo(leader.player());
                helper.assertTrue(distance < 4.0, "still " + distance + " blocks away");
                helper.assertTrue(follower.player().getHealth() == 20.0F, "got hurt on the way");
            });
        }));
    }

    @GameTest(maxTicks = 2000, padding = PADDING, skyAccess = true)
    public void fightsBack(GameTestHelper helper) {
        withBot(helper, "FightBot", bot -> {
            bot.record().still = false;
            command(helper, "give FightBot minecraft:iron_sword");
            command(helper, "effect give FightBot minecraft:resistance infinite 2");
            Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new Vec3(6.5, 1.0, 6.5));
            command(helper, "item replace entity " + zombie.getStringUUID() + " armor.head with minecraft:leather_helmet");
            helper.succeedWhen(() -> helper.assertFalse(zombie.isAlive(), "zombie has " + zombie.getHealth() + " health"));
        });
    }

    @GameTest(maxTicks = 400, padding = PADDING, skyAccess = true)
    public void takesKnockbackFromPlayers(GameTestHelper helper) {
        withBot(helper, "PunchBot", bot -> withBot(helper, "PuncherBot", puncher -> helper.runAfterDelay(80, () -> {
            Vec3 start = helper.absoluteVec(new Vec3(4.5, 1.0, 4.5));
            command(helper, "tp PunchBot " + coordinates(start));
            command(helper, "tp PuncherBot " + coordinates(start.add(-1.5, 0.0, 0.0)));
            puncher.player().attack(bot.player());
            helper.assertTrue(bot.player().getHealth() < 20.0F, "took no damage");
            helper.runAfterDelay(12, () -> {
                double moved = bot.player().position().distanceTo(start);
                helper.assertTrue(moved > 0.4, "only moved " + moved + " blocks");
                helper.succeed();
            });
        })));
    }

    @GameTest(maxTicks = 600, padding = PADDING, skyAccess = true)
    public void eatsWhenHungry(GameTestHelper helper) {
        withBot(helper, "HungryBot", bot -> {
            bot.player().getInventory().add(new ItemStack(Items.COOKED_BEEF, 4));
            bot.player().getFoodData().setFoodLevel(6);
            helper.succeedWhen(() -> helper.assertTrue(bot.player().getFoodData().getFoodLevel() > 12, "still hungry"));
        });
    }

    // --- chat

    @GameTest(maxTicks = 9_000, padding = PADDING, skyAccess = true)
    public void answersInChat(GameTestHelper helper) throws IOException {
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer api = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        api.createContext("/v1/chat/completions", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(body);
            String line = body.contains("whispered") ? "psst, hi" : "\\\"ChattyBot: yo whats up\\\"";
            byte[] answer = ("{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"" + line + "\"}}]}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        api.start();

        ModConfig.Ai ai = FakePlayersMod.config().ai;
        ai.provider = "custom";
        ai.baseUrl = "http://127.0.0.1:" + api.getAddress().getPort() + "/v1";
        ai.minSecondsBetweenRequests = 0;

        List<String> chat = new CopyOnWriteArrayList<>();
        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, _) ->
            chat.add(sender.getGameProfile().name() + ": " + message.decoratedContent().getString()));

        withBot(helper, "ChattyBot", bot -> {
            ServerPlayer human = helper.makeMockServerPlayerInLevel();
            helper.assertFalse(VirtualConnection.isFake(human), "mock player is seen as fake");
            PlayerChatMessage message = PlayerChatMessage.unsigned(human.getUUID(), "hey chatty how are you");
            server(helper).getPlayerList().broadcastChatMessage(message, human, ChatType.bind(ChatType.CHAT, human));
            command(helper, "execute as " + human.getStringUUID() + " run msg ChattyBot are you there");

            helper.succeedWhen(() -> {
                realTime();
                helper.assertTrue(chat.contains("ChattyBot: yo whats up"), "chat is " + chat);
                helper.assertTrue(requests.stream().anyMatch(body -> body.contains("whispered") && body.contains("are you there")), "whisper not answered");
                helper.assertTrue(requests.stream().anyMatch(body -> body.contains("hey chatty how are you")), "chat not sent to the AI");
                String prompt = JsonParser.parseString(requests.getFirst()).getAsJsonObject().getAsJsonArray("messages").toString();
                helper.assertTrue(prompt.contains("ChattyBot"), "no persona");
                api.stop(0);
                ai.provider = "gemini";
                server(helper).getPlayerList().remove(human);
            });
        });
    }

    @GameTest
    public void cleansAnswers(GameTestHelper helper) {
        helper.assertValueEqual("hello there", ChatDirector.clean("<think>hm\nhm</think>\n\"hello there\"\nmore", "Bob"), "quotes");
        helper.assertValueEqual("hi", ChatDirector.clean("Bob: hi", "Bob"), "name");
        helper.assertValueEqual("hi", ChatDirector.clean("\"<Bob> hi\"", "Bob"), "quoted name");
        helper.assertValueEqual("op me", ChatDirector.clean("//op me", "Bob"), "command");
        helper.assertValueEqual("", ChatDirector.clean("SKIP.", "Bob"), "skip");
        helper.assertTrue(ChatDirector.clean("word ".repeat(100), "Bob").length() <= 160, "too long");
        helper.assertTrue(ChatDirector.mentions("yo dinner, wyd", "Dinnerbone"), "start of a name");
        helper.assertTrue(ChatDirector.mentions("hi jeb!", "jeb_"), "name without symbols");
        helper.assertFalse(ChatDirector.mentions("the din is loud", "Dinnerbone"), "too short");
        helper.succeed();
    }

    // --- other mods

    @GameTest(maxTicks = 400, padding = PADDING, skyAccess = true)
    public void genderModApplies(GameTestHelper helper) {
        if (!FabricLoader.getInstance().isModLoaded("female_gender_mod")) {
            helper.succeed();
            return;
        }
        withBot(helper, "GenderBot", bot -> {
            command(helper, "setgender GenderBot female");
            Path file = server(helper).getWorldPath(LevelResource.ROOT).resolve("female_gender_mod_players.json");
            helper.succeedWhen(() -> {
                try {
                    String saved = Files.exists(file) ? Files.readString(file) : "";
                    helper.assertTrue(saved.contains(bot.uuid().toString()), "not saved: " + saved);
                    FakePlayersMod.LOGGER.info("GENDER MOD APPLIED: {}", saved);
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            });
        });
    }

    // --- helpers

    /// Adds a fake player on a platform in the test area, who stands still until told otherwise
    private static void withBot(GameTestHelper helper, String name, Consumer<Bot> test) {
        for (BlockPos pos : BlockPos.betweenClosed(helper.absolutePos(new BlockPos(-6, 0, -6)), helper.absolutePos(new BlockPos(18, 0, 14)))) {
            helper.getLevel().setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
        }
        UUID uuid = UUID.nameUUIDFromBytes(("test:" + name + System.nanoTime()).getBytes(StandardCharsets.UTF_8));
        CompletableFuture<Bot> joined = manager().join(new GameProfile(uuid, name));
        joined.whenComplete((bot, error) -> {
            if (error != null) {
                throw new IllegalStateException(error);
            }
            bot.record().still = true;
            // joining finishes in the middle of a tick, and the player's client only counts as loaded a bit later
            helper.runAfterDelay(40, () -> {
                Vec3 pos = helper.absoluteVec(new Vec3(4.5, 1.0, 4.5));
                command(helper, "tp " + name + " " + coordinates(pos));
                command(helper, "gamemode survival " + name);
                helper.runAfterDelay(3, () -> test.accept(bot));
            });
        });
        if (joined.isCompletedExceptionally()) {
            helper.fail(name + " could not join");
        }
    }

    /// Tests may end up millions of blocks away, where the default format would be something like 1.0E7
    private static String coordinates(Vec3 pos) {
        return String.format(java.util.Locale.ROOT, "%.4f %.4f %.4f", pos.x, pos.y, pos.z);
    }

    private static void command(GameTestHelper helper, String command) {
        MinecraftServer server = server(helper);
        CommandSourceStack source = server.createCommandSourceStack().withSource(CommandSource.NULL);
        server.getCommands().performPrefixedCommand(source, command);
    }

    /// Test servers tick as fast as they can, which is too fast for anything waiting on the network
    private static void realTime() {
        LockSupport.parkNanos(5_000_000);
    }

    private static MinecraftServer server(GameTestHelper helper) {
        return helper.getLevel().getServer();
    }

    private static BotManager manager() {
        BotManager manager = FakePlayersMod.manager();
        if (manager == null) {
            throw new IllegalStateException("Not started");
        }
        return manager;
    }
}
