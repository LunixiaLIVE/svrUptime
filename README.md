# ⏱️ svrUptime

Shows how long your world has been running, in Minecraft time and real time.

Server-side. Works in singleplayer and on servers; players don't need to install it.

**Download:** [Modrinth](https://modrinth.com/project/svruptime) | [CurseForge](https://www.curseforge.com/minecraft/mc-mods/svruptime)

## ✨ Features

- 🌅 **Sunrise report**: posts the world's uptime in chat at the start of each Minecraft day.
- 🌙 **Evening message**: a short line in chat when night falls.
- ⏱️ **Two clocks**: Minecraft Time (days, months, years, up to millennia) and Real Time (seconds up to decades).
- 🔍 **Query any time**: pick the largest unit and the rest fills in below it, down to ticks.
- 😴 **Sleep setting**: choose whether Real Time counts the nights players slept through.
- ✏️ **Custom messages**: set your own morning and evening text, with § color codes.
- 🛠️ **Admin toggles**: turn each message on or off in game, no restart.

## ⌨️ How to use

- `/uptime query` shows both clocks. `/ut` works for every command.
- `/uptime query gametime [unit]` or `/uptime query realtime [unit]` shows one clock, for example `/uptime query gametime days`.
- `/uptime help` lists the commands.
- Admins: `/uptime admin broadcast|morning|evening enable|disable` turns each message on or off.
- `/uptime admin sleeptime enable|disable` sets whether Real Time counts slept nights.
- `/uptime admin status` shows the settings; `/uptime admin reload` reloads the config.
- Settings are in `config/svruptime.json`.

## 📦 Requirements

- Minecraft 26.4.x, Fabric or NeoForge (one jar).
- Fabric API on Fabric.
- For Minecraft 26.1 to 26.3, use svrUptime 1.2.7.

## 🌿 Branches

This `main` branch is docs only. The code for each Minecraft version is on its own branch, with its own `CHANGELOG.md`.

| Branch | Minecraft | Loader | Latest | Changelog |
|:--|:--|:--|:--|:--|
| [`multi_26.4`](https://github.com/LunixiaLIVE/svrUptime/tree/multi_26.4) | 26.4, 26.4.1 | Fabric, NeoForge | 1.2.8 | [CHANGELOG](https://github.com/LunixiaLIVE/svrUptime/blob/multi_26.4/CHANGELOG.md) |
| [`multi_26.1-3`](https://github.com/LunixiaLIVE/svrUptime/tree/multi_26.1-3) | 26.1 to 26.3 | Fabric, NeoForge | 1.2.7 | [CHANGELOG](https://github.com/LunixiaLIVE/svrUptime/blob/multi_26.1-3/CHANGELOG.md) |
| [`multi_1.21.11`](https://github.com/LunixiaLIVE/svrUptime/tree/multi_1.21.11) | 1.21.11 | Fabric, NeoForge | 1.2.5 | [CHANGELOG](https://github.com/LunixiaLIVE/svrUptime/blob/multi_1.21.11/CHANGELOG.md) |
| [`multi_1.21`](https://github.com/LunixiaLIVE/svrUptime/tree/multi_1.21) | 1.21 to 1.21.10 | Fabric, NeoForge | 1.2.5 | [CHANGELOG](https://github.com/LunixiaLIVE/svrUptime/blob/multi_1.21/CHANGELOG.md) |
| [`plugin_1.21.11`](https://github.com/LunixiaLIVE/svrUptime/tree/plugin_1.21.11) | 1.21.11 | Paper | 1.2.5 | |
| [`multi_26.2`](https://github.com/LunixiaLIVE/svrUptime/tree/multi_26.2) | 26.2.x | Fabric, NeoForge | 1.2.6 (archived) | [CHANGELOG](https://github.com/LunixiaLIVE/svrUptime/blob/multi_26.2/CHANGELOG.md) |
| [`multi_26.1`](https://github.com/LunixiaLIVE/svrUptime/tree/multi_26.1) | 26.1 to 26.1.2 | Fabric, NeoForge | 1.2.6 (archived) | [CHANGELOG](https://github.com/LunixiaLIVE/svrUptime/blob/multi_26.1/CHANGELOG.md) |

### 🛠️ Building from source

Needs Java 25.

```bash
git clone -b multi_26.4 https://github.com/LunixiaLIVE/svrUptime.git
cd svrUptime
sh gradlew build    # Windows: gradlew.bat build
```

The jar is in `build/libs/` and runs on both Fabric and NeoForge.

## 🔗 Links

- [Lunixia's Minecraft QOL Mods](https://github.com/LunixiaLIVE/Lunixia-Minecraft-QOL-Mods): the hub for all my mods
- [Discord](https://discord.gg/J9QnJWDFB3)
- [Issues](https://github.com/LunixiaLIVE/svrUptime/issues)

## 📄 License

MIT. See [LICENSE](https://github.com/LunixiaLIVE/svrUptime/blob/multi_26.4/LICENSE).
