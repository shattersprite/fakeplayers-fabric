package dev.goonerserver.fakeplayers;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import java.util.List;
import java.util.stream.Collectors;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/// Only what vanilla has no command for; `/tp`, `/kill`, `/kick`, `/give` and so on already work on fake players
final class FakePlayerCommand {
    private static final SimpleCommandExceptionType NOT_RUNNING = new SimpleCommandExceptionType(Component.literal("The server is still starting"));

    private FakePlayerCommand() {
    }

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(literal("fakeplayer")
            .requires(Commands.hasPermission(Commands.LEVEL_ADMINS))
            .then(literal("add").then(argument("names", StringArgumentType.greedyString())
                .suggests((_, builder) -> SharedSuggestionProvider.suggest(FakePlayersMod.config().roster, builder))
                .executes(FakePlayerCommand::add)))
            .then(literal("remove")
                .then(literal("*").executes(FakePlayerCommand::removeAll))
                .then(online("name").executes(context -> {
                    Bot bot = getOnline(context);
                    manager().leave(bot, true);
                    return reply(context, bot.name() + " left");
                })))
            .then(literal("forget").then(known("name").executes(context -> {
                BotRecord record = getRecord(context);
                manager().forget(record);
                return reply(context, "Forgot " + record.name);
            })))
            .then(literal("list").executes(FakePlayerCommand::list))
            .then(literal("say").then(online("name").then(argument("message", StringArgumentType.greedyString()).executes(context -> {
                manager().chat().say(getOnline(context), StringArgumentType.getString(context, "message"));
                return Command.SINGLE_SUCCESS;
            }))))
            .then(literal("ping").then(known("name").then(argument("ms", IntegerArgumentType.integer(1, 5000)).executes(context -> {
                BotRecord record = getRecord(context);
                record.ping = IntegerArgumentType.getInteger(context, "ms");
                manager().save();
                return reply(context, record.name + " now has a ping of around " + record.ping + " ms, which takes a minute or two to show");
            }))))
            .then(literal("persona").then(known("name").then(argument("description", StringArgumentType.greedyString()).executes(context -> {
                BotRecord record = getRecord(context);
                record.persona = StringArgumentType.getString(context, "description");
                manager().save();
                return reply(context, "Changed the personality of " + record.name);
            }))))
            .then(literal("still").then(known("name").then(argument("still", BoolArgumentType.bool()).executes(context -> {
                BotRecord record = getRecord(context);
                record.still = BoolArgumentType.getBool(context, "still");
                manager().save();
                return reply(context, record.name + (record.still ? " stays where they are" : " moves around"));
            }))))
            .then(literal("follow").then(online("name")
                .executes(context -> {
                    Bot bot = getOnline(context);
                    bot.brain().follow(null);
                    return reply(context, bot.name() + " no longer follows anyone");
                })
                .then(argument("player", EntityArgument.player()).executes(context -> {
                    Bot bot = getOnline(context);
                    ServerPlayer target = EntityArgument.getPlayer(context, "player");
                    bot.brain().follow(target);
                    return reply(context, bot.name() + " follows " + target.getGameProfile().name());
                }))))
            .then(literal("population")
                .then(literal("off").executes(context -> {
                    FakePlayersMod.config().population.enabled = false;
                    FakePlayersMod.saveConfig(context.getSource().getServer());
                    return reply(context, "Fake players no longer join and leave by themselves");
                }))
                .then(argument("min", IntegerArgumentType.integer(0)).then(argument("max", IntegerArgumentType.integer(0))
                    .executes(FakePlayerCommand::setPopulation))))
            .then(literal("count")
                .then(literal("extra").then(argument("amount", IntegerArgumentType.integer()).executes(context -> {
                    FakePlayersMod.config().counts.extraOnline = IntegerArgumentType.getInteger(context, "amount");
                    FakePlayersMod.saveConfig(context.getSource().getServer());
                    return reply(context, "The server list now shows " + FakePlayersMod.config().counts.extraOnline + " more players than are online");
                })))
                .then(literal("max").then(argument("amount", IntegerArgumentType.integer(0)).executes(context -> {
                    int max = IntegerArgumentType.getInteger(context, "amount");
                    FakePlayersMod.config().counts.maxOverride = max;
                    FakePlayersMod.saveConfig(context.getSource().getServer());
                    return reply(context, max == 0 ? "The server list now shows the real maximum" : "The server list now shows a maximum of " + max);
                }))))
            .then(literal("ai")
                .then(literal("on").executes(context -> setAi(context, true)))
                .then(literal("off").executes(context -> setAi(context, false)))
                .then(literal("test").executes(FakePlayerCommand::testAi)))
            .then(literal("reload").executes(context -> {
                FakePlayersMod.reloadConfig();
                manager().resetPopulation();
                context.getSource().getServer().invalidateStatus();
                return reply(context, "Reloaded config/fakeplayers.json");
            })));
    }

    // --- subcommands

    private static int add(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        BotManager manager = manager();
        String[] names = StringArgumentType.getString(context, "names").trim().split("[\\s,]+");
        for (String name : names) {
            manager.join(name).whenComplete((bot, error) -> {
                if (error != null) {
                    context.getSource().sendFailure(Component.literal(BotManager.describe(error)));
                } else {
                    reply(context, "Added " + bot.name() + " (" + bot.uuid() + ")");
                }
            });
        }
        return names.length;
    }

    private static int removeAll(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        BotManager manager = manager();
        List<Bot> bots = List.copyOf(manager.online());
        bots.forEach(bot -> manager.leave(bot, true));
        reply(context, bots.size() + " fake players left");
        return bots.size();
    }

    private static int list(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        BotManager manager = manager();
        String online = manager.online().stream()
            .map(bot -> {
                ServerPlayer player = bot.player();
                return bot.name() + (player == null ? "" : " (" + player.connection.latency() + " ms)");
            })
            .collect(Collectors.joining(", "));
        String offline = manager.records().stream()
            .filter(record -> manager.byName(record.name) == null)
            .map(record -> record.name)
            .collect(Collectors.joining(", "));
        reply(context, "Online: " + (online.isEmpty() ? "nobody" : online) + "\nOffline: " + (offline.isEmpty() ? "nobody" : offline));
        return manager.online().size();
    }

    private static int setPopulation(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        BotManager manager = manager();
        ModConfig config = FakePlayersMod.config();
        config.population.min = IntegerArgumentType.getInteger(context, "min");
        config.population.max = Math.max(config.population.min, IntegerArgumentType.getInteger(context, "max"));
        config.population.enabled = true;
        FakePlayersMod.saveConfig(context.getSource().getServer());
        manager.resetPopulation();

        long available = manager.records().stream().filter(record -> !record.dismissed).count()
            + config.roster.stream().filter(name -> manager.findRecord(name) == null).count();
        String hint = available < config.population.max
            ? ". Only " + available + " names are available for this, add more to the roster in config/fakeplayers.json" : "";
        return reply(context, "Between " + config.population.min + " and " + config.population.max + " fake players will be online" + hint);
    }

    private static int setAi(CommandContext<CommandSourceStack> context, boolean enabled) {
        FakePlayersMod.config().ai.enabled = enabled;
        FakePlayersMod.saveConfig(context.getSource().getServer());
        return reply(context, "AI chat is now " + (enabled ? "on" : "off"));
    }

    private static int testAi(CommandContext<CommandSourceStack> context) {
        ModConfig.Ai config = FakePlayersMod.config().ai;
        if (!LlmClient.isConfigured(config)) {
            context.getSource().sendFailure(Component.literal(
                "AI chat is off or has no key. Set ai.apiKey in config/fakeplayers.json (or FAKEPLAYERS_API_KEY), then /fakeplayer reload"));
            return 0;
        }
        LlmClient.complete(config, "You are a Minecraft player. Answer in under ten words.", "Say hi.").whenCompleteAsync((answer, error) -> {
            if (error != null) {
                context.getSource().sendFailure(Component.literal("Failed: " + BotManager.describe(error)));
            } else {
                reply(context, LlmClient.model(config) + " answered: " + answer.strip());
            }
        }, context.getSource().getServer());
        return reply(context, "Asking " + LlmClient.model(config) + "...");
    }

    // --- helpers

    private static RequiredArgumentBuilder<CommandSourceStack, String> online(String name) {
        return argument(name, StringArgumentType.word()).suggests((_, builder) -> {
            BotManager manager = FakePlayersMod.manager();
            return manager == null ? builder.buildFuture() : SharedSuggestionProvider.suggest(manager.online().stream().map(Bot::name), builder);
        });
    }

    private static RequiredArgumentBuilder<CommandSourceStack, String> known(String name) {
        return argument(name, StringArgumentType.word()).suggests((_, builder) -> {
            BotManager manager = FakePlayersMod.manager();
            return manager == null ? builder.buildFuture() : SharedSuggestionProvider.suggest(manager.records().stream().map(record -> record.name), builder);
        });
    }

    private static BotManager manager() throws CommandSyntaxException {
        BotManager manager = FakePlayersMod.manager();
        if (manager == null) {
            throw NOT_RUNNING.create();
        }
        return manager;
    }

    private static Bot getOnline(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        String name = StringArgumentType.getString(context, "name");
        Bot bot = manager().byName(name);
        if (bot == null) {
            throw new SimpleCommandExceptionType(Component.literal("There is no fake player named " + name + " online")).create();
        }
        return bot;
    }

    private static BotRecord getRecord(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        String name = StringArgumentType.getString(context, "name");
        BotRecord record = manager().findRecord(name);
        if (record == null) {
            throw new SimpleCommandExceptionType(Component.literal("There is no fake player named " + name)).create();
        }
        return record;
    }

    /// Not broadcast to other operators, nor written to the log
    private static int reply(CommandContext<CommandSourceStack> context, String message) {
        context.getSource().sendSuccess(() -> Component.literal(message), false);
        return Command.SINGLE_SUCCESS;
    }
}
