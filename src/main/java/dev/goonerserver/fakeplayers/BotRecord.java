package dev.goonerserver.fakeplayers;

import com.google.common.collect.ImmutableMultimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/// Everything about a fake player that is remembered while they are offline
public final class BotRecord {
    public UUID uuid;
    public String name;
    public @Nullable String skinValue;
    public @Nullable String skinSignature;
    public int ping;
    public String persona = "";
    /// Stays in place, only looking around
    public boolean still;
    /// Whether they were online when the server last stopped, and so should rejoin
    public boolean online;
    /// Set once removed by an admin or kicked, which keeps automatic population from bringing them back
    public boolean dismissed;

    @SuppressWarnings("unused") // Gson
    private BotRecord() {
    }

    BotRecord(GameProfile profile, int ping, String persona) {
        this.ping = ping;
        this.persona = persona;
        this.updateProfile(profile);
    }

    /// Players can change both their name and skin at any time
    void updateProfile(GameProfile profile) {
        this.uuid = profile.id();
        this.name = profile.name();
        for (Property property : profile.properties().get("textures")) {
            this.skinValue = property.value();
            this.skinSignature = property.signature();
        }
    }

    GameProfile toProfile() {
        if (this.skinValue == null) {
            return new GameProfile(this.uuid, this.name);
        }
        Property textures = new Property("textures", this.skinValue, this.skinSignature);
        return new GameProfile(this.uuid, this.name, new PropertyMap(ImmutableMultimap.of("textures", textures)));
    }

    boolean isValid() {
        return this.uuid != null && this.name != null;
    }
}
