package dev.goonerserver.fakeplayers;

import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;

/// Checks what an actual client gets to see. The screenshots end up in `build/run/clientGameTest/screenshots`
///
/// With `-PtestServer=<address>`, this looks at a server that is already running instead, such as that of
/// `runClientServer` in the Paper project.
public final class FakePlayerClientTest implements FabricClientGameTest {
    private static final UUID JEB = UUID.fromString("853c80ef-3c37-49fd-aa49-938b674adae6");

    @Override
    public void runTest(ClientGameTestContext context) {
        String address = System.getProperty("fakeplayers.testServer");
        if (address != null) {
            this.testRemote(context, address);
        } else {
            this.testSingleplayer(context);
        }
    }

    private void testSingleplayer(ClientGameTestContext context) {
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            var server = world.getServer();
            server.runCommand("fakeplayer add jeb_ Dinnerbone");
            context.waitFor(FakePlayerClientTest::seesBoth, 1200);
            server.runCommand("fakeplayer still jeb_ true");
            server.runCommand("fakeplayer still Dinnerbone true");
            server.runCommand("fakeplayer follow jeb_ @p");
            server.runCommand("fakeplayer follow Dinnerbone @p");
            server.runCommand("gamemode creative @p");
            server.runCommand("execute as @p at @s run tp @s ~ ~ ~ 0 5");
            server.runCommand("execute at @p run tp jeb_ ~-0.8 ~ ~3");
            server.runCommand("execute at @p run tp Dinnerbone ~0.8 ~ ~3");
            server.runCommand("setgender jeb_ female");
            server.runCommand("fakeplayer say jeb_ hey, nice world");
            context.waitTicks(100);
            this.check(context, 0);
            this.takeScreenshots(context, "fake-players");
        }
    }

    private void testRemote(ClientGameTestContext context, String address) {
        context.runOnClient(client -> ConnectScreen.startConnecting(
            new TitleScreen(), client, ServerAddress.parseString(address), new ServerData("Test", address, ServerData.Type.OTHER), false, null));
        // tests run as fast as they can, which is too fast for an actual server
        context.waitFor(client -> {
            sleep(20);
            return seesBoth(client);
        }, 3000);
        // that server gives jeb_ a ping of 200, but clients are only told about changes every 30 seconds
        context.waitFor(client -> {
            sleep(20);
            return client.getConnection().getPlayerInfo(JEB).getLatency() > 100;
        }, 2500);
        this.check(context, 100);
        this.takeScreenshots(context, "remote");
        context.runOnClient(client -> client.disconnectFromWorld(net.minecraft.network.chat.Component.literal("Done")));
        context.waitTicks(5);
        context.setScreen(TitleScreen::new);
    }

    private static boolean seesBoth(Minecraft client) {
        return client.getConnection() != null
            && client.getConnection().getPlayerInfo(JEB) != null
            && client.getConnection().getPlayerInfo("Dinnerbone") != null;
    }

    private void check(ClientGameTestContext context, int minPing) {
        context.runOnClient(client -> {
            PlayerInfo info = client.getConnection().getPlayerInfo(JEB);
            if (info.getLatency() <= minPing) {
                throw new AssertionError("The client sees a ping of " + info.getLatency());
            }
            if (client.level.players().stream().noneMatch(player -> player.getUUID().equals(JEB))) {
                throw new AssertionError("The client sees no player");
            }
        });
    }

    private void takeScreenshots(ClientGameTestContext context, String name) {
        context.takeScreenshot(name);
        context.getInput().holdKey(options -> options.keyPlayerList);
        context.waitTicks(5);
        context.takeScreenshot(name + "-tab-list");
        context.getInput().releaseKey(options -> options.keyPlayerList);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
