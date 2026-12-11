<p><img src="docs/icon.svg" alt="YuiFootball" width="64" height="64" /></p>

# YuiFootball

[![CI](https://github.com/Cherry7593/YuiFootball/actions/workflows/ci.yml/badge.svg)](https://github.com/Cherry7593/YuiFootball/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

[简体中文](README.md) | English

A football (soccer) plugin for Minecraft: field creation and management, entity-based ball physics, dribbling / passing / shooting / dashing, and a referee match panel.

> In-game text ships in Simplified Chinese by default. All player-facing strings live in `messages.yml` and can be translated.

## Requirements

- Server: Paper / Folia 26.2+ (`folia-supported: true`)
- Java 25
- Broadcast camera hosting (`spec`) is not supported yet

## Installation

1. Download `YuiFootball-<version>.jar` from [Releases](https://github.com/Cherry7593/YuiFootball/releases).
2. Drop it into your server's `plugins/` directory and restart the server.
3. On first start, `plugins/YuiFootball/config.yml` and `messages.yml` are generated.

## Quick start

1. Run `/yf create <id>` to start the guided setup. Follow the BossBar and use the selection tool to mark the total area, the pitch, the red / blue goals and the ball spawn, confirming each step with Shift+right-click or `/yf confirm`.
2. New fields start disabled; enable one with `/yf enable <id>`.
3. Run `/yf referee` to get the referee whistle, then right-click inside a field to open the match panel and start a match.
4. Run `/yf testball` to spawn a temporary ball in front of you to try out the controls.

## Commands & permissions

Everything lives under `/yuifootball` (alias `/yf`). Running `/yf` with no arguments shows the help.

| Command | Description |
|---|---|
| `/yf create <id>` | Start guided field creation |
| `/yf confirm` \| `back` \| `cancel` | Confirm, go back, or cancel the current creation step |
| `/yf tool` | Get the selection tool |
| `/yf pos1` \| `pos2` | Set a manual selection point at your position |
| `/yf settotal` \| `setfield` \| `setredgoal` \| `setbluegoal <id>` | Change a field's regions |
| `/yf setball <id>` | Set the ball spawn to your position |
| `/yf reset <id>` | Reset the ball to its spawn |
| `/yf enable` \| `disable` \| `info` \| `delete <id>` | Manage fields |
| `/yf skin <player\|reset>` | Change the current field's ball skin, or restore the default |
| `/yf testball [player]` | Spawn a temporary ball, optionally with a player's skin |
| `/yf referee` | Get the referee whistle to open the match panel inside a field |
| `/yf gui` | Open the config menu while inside a field's total area |
| `/yf reload` | Reload config, messages and field files; cancels ongoing creations and matches |

| Permission | Default | Description |
|---|---|---|
| `yuifootball.admin` | op | All subcommands (includes `yuifootball.referee`) |
| `yuifootball.referee` | op | `/yf referee`: get the referee whistle and open the match panel inside a field |

## Files

| Path (`plugins/YuiFootball/`) | Contents |
|---|---|
| `config.yml` | Appearance, physics, interaction and match settings shared by all fields |
| `messages.yml` | Player-facing text (`&` color codes) |
| `fields/<id>.yml` | One file per field; deleted fields are archived in `fields/archive/` |

## Building from source

Requires JDK 25.

```bash
./gradlew build    # build and run tests; output: build/libs/YuiFootball-<version>.jar
./gradlew deploy   # build and copy into your local test server's plugins/
```

`deploy` needs your local test server directory, set in `~/.gradle/gradle.properties` (do not commit it):

```properties
yuifootball.testServerDir=/path/to/server
```

Or pass it once: `./gradlew deploy -Pyuifootball.testServerDir=/path/to/server`.

## License

[MIT](LICENSE)
