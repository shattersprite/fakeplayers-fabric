package dev.goonerserver.fakeplayers;

import java.util.List;
import java.util.Random;
import java.util.UUID;

/// Gives everyone a personality of their own, which can be replaced through `/fakeplayer persona`
final class Personas {
    private static final List<String> CHARACTER = List.of(
        "laid back and easily amused", "competitive and likes to brag a little", "shy, only says a few words at a time",
        "curious and asks lots of questions", "sarcastic but friendly", "always cheerful", "a bit grumpy but means well",
        "easily distracted and changes topics", "helpful and likes explaining game mechanics", "dramatic about small things"
    );
    private static final List<String> INTEREST = List.of(
        "building houses", "mining for diamonds", "redstone", "exploring far away from spawn", "farming and animals",
        "PvP", "collecting every item", "decorating", "fishing", "fighting bosses"
    );
    private static final List<String> STYLE = List.of(
        "types in all lowercase without punctuation", "uses normal capitalization and punctuation",
        "uses abbreviations like idk, tbh and rn", "makes the occasional typo", "often says lol or lmao", "uses very short messages"
    );

    private Personas() {
    }

    static String pick(UUID uuid) {
        Random random = new Random(uuid.getMostSignificantBits() ^ uuid.getLeastSignificantBits());
        return pick(CHARACTER, random) + "; into " + pick(INTEREST, random) + "; " + pick(STYLE, random);
    }

    private static String pick(List<String> options, Random random) {
        return options.get(random.nextInt(options.size()));
    }
}
