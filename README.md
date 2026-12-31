# Fake Players (Minecraft 26.3, Fabric)

Server-side mod. Put `fakeplayers-1.0.0+mc26.3.jar` (see [Building](#building)) and Fabric API in the server's `mods` folder. Players need nothing installed.

## Commands (admins)

| Command | What it does |
| --- | --- |
| `/fakeplayer add <names>` | Joins one or more fake players, with the real account's UUID and skin |
| `/fakeplayer remove <name or *>` | Makes them leave |
| `/fakeplayer forget <name>` | Drops what the mod remembers about one |
| `/fakeplayer list` | Shows them |
| `/fakeplayer say <name> <text>` | Makes one chat |
| `/fakeplayer ping <name> <ms>` | Sets their ping |
| `/fakeplayer persona <name> <text>` | Describes how they should talk |
| `/fakeplayer still <name> <true or false>` | Stops or allows moving around |
| `/fakeplayer follow <name> [player]` | Follows a player; leave the player out to stop |
| `/fakeplayer population <min> <max>` or `off` | Joins and leaves roster players automatically |
| `/fakeplayer count extra <n>` | Adds to the online count in the server list |
| `/fakeplayer count max <n>` | Changes the shown maximum (0 = the real one) |
| `/fakeplayer ai on`, `off` or `test` | AI chat |
| `/fakeplayer reload` | Re-reads the config |

Fake players can join even while the whitelist is on. With `enforce-whitelist` turned on, reloading the whitelist kicks those who are not on it.

Ordinary commands (`/tp`, `/kill`, `/give`, `/gamemode`, `/ban`, other mods' commands) work on them by name.

## AI chat

After the first start, open `config/fakeplayers.json` and set, under `ai`:

- `provider`: `gemini` or `nvidia` (or `custom` with a `baseUrl` for another OpenAI-compatible server)
- `apiKey`: your key, or leave it empty and set the `FAKEPLAYERS_API_KEY` environment variable
- `serverDescription`: a sentence about your server

Then run `/fakeplayer reload` and `/fakeplayer ai test`. Recent chat and player names are sent to that provider.

## Building

Needs a Java 25 JDK in `JAVA_HOME`: `gradlew.bat build`. The jar ends up in `build/libs`.
