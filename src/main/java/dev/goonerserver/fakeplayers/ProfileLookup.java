package dev.goonerserver.fakeplayers;

import com.google.common.collect.ImmutableMultimap;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/// Finds the UUID and signed skin of an account by its name. This asks Mojang directly instead of going through the
/// server's own profile cache, as that makes up UUIDs when the server is in offline mode.
public final class ProfileLookup {
    private static final String BY_NAME = "https://api.minecraftservices.com/minecraft/profile/lookup/name/";
    private static final String BY_ID = "https://sessionserver.mojang.com/session/minecraft/profile/";
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    private ProfileLookup() {
    }

    /// @param name must already be a valid player name
    /// @return the profile, empty if there is no such account, or a failed future if Mojang couldn't be asked
    public static CompletableFuture<Optional<GameProfile>> find(String name) {
        return get(BY_NAME + name).thenCompose(account -> {
            if (account.isEmpty()) {
                return CompletableFuture.completedFuture(Optional.empty());
            }
            return get(BY_ID + account.get().get("id").getAsString() + "?unsigned=false")
                .thenApply(profile -> profile.map(ProfileLookup::parse));
        });
    }

    private static CompletableFuture<Optional<JsonObject>> get(String url) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15)).build();
        return HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString()).thenApply(response -> switch (response.statusCode()) {
            case 200 -> Optional.of(JsonParser.parseString(response.body()).getAsJsonObject());
            case 204, 404 -> Optional.empty();
            case 429 -> throw new CompletionException(new IOException("Mojang is rate limiting this server, try again in a minute"));
            default -> throw new CompletionException(new IOException("Mojang answered with HTTP " + response.statusCode()));
        });
    }

    private static GameProfile parse(JsonObject json) {
        UUID uuid = parseUndashed(json.get("id").getAsString());
        ImmutableMultimap.Builder<String, Property> properties = ImmutableMultimap.builder();
        for (JsonElement element : json.getAsJsonArray("properties")) {
            JsonObject property = element.getAsJsonObject();
            String name = property.get("name").getAsString();
            String signature = property.has("signature") ? property.get("signature").getAsString() : null;
            properties.put(name, new Property(name, property.get("value").getAsString(), signature));
        }
        return new GameProfile(uuid, json.get("name").getAsString(), new PropertyMap(properties.build()));
    }

    private static UUID parseUndashed(String id) {
        return new UUID(Long.parseUnsignedLong(id.substring(0, 16), 16), Long.parseUnsignedLong(id.substring(16), 16));
    }
}
