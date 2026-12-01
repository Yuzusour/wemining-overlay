# WeMining Overlay

A client-side Fabric mod for **Minecraft 26.2** that turns your Litematica area selection into a
through-wall block highlighter, with per-block colors and an optional alarm.

> Highlights whitelisted blocks inside your Litematica selection through walls with per-block colors,
> updating instantly as blocks change, and raises an optional sound-and-chat alarm for blacklisted blocks.

## Features

- **Selection-scoped**: reads your current Litematica selection (`NORMAL` and `SIMPLE` modes), nothing else is touched.
- **Through-wall overlay**: translucent fill + outline rendered with `NO_DEPTH` pipelines, so ores behind stone are visible.
- **Block whitelist**: match by block ID, plus a `waterlogged=true` rule with a skip list (glow lichen by default).
- **Exposed-only scanning**: only keeps blocks the client would actually render (at least one exposed face), which also makes it fast.
- **Per-block colors**: `minecraft:block_id=#RRGGBB` entries; unlisted blocks use the global fill color.
- **Instant updates**: a `LevelChunk#setBlockState` mixin marks affected chunks dirty, so breaking a block updates the overlay within one tick.
- **Alarm**: every N seconds (slider, default 30 s) it finds the nearest alarm block, plays a sound, posts a clickable coordinate in chat, and adds a waypoint in Xaero (map marker + XaeroPlus beam) if Xaero is installed.
- **Masa-style config UI**: single-page config with the usual mod switcher, plus a built-in usage guide.

## Requirements

| Requirement | Version |
|---|---|
| Minecraft | 26.2 |
| Fabric Loader | ≥ 0.19.3 |
| Java | 25 |
| [MaLiLib](https://www.curseforge.com/minecraft/mc-mods/malilib) | 0.29.x |
| [Litematica](https://www.curseforge.com/minecraft/mc-mods/litematica) | ≥ 0.28.4 |

Optional: [Mod Menu](https://modrinth.com/mod/modmenu) (config button), [Xaero's Minimap](https://modrinth.com/mod/xaeros-minimap) + XaeroPlus (alarm waypoint / beam).

## Install

1. Drop `wemining-overlay-0.1.0.jar` into your `mods/` folder.
2. Make sure MaLiLib and Litematica are installed.
3. Launch, select an area with Litematica, press `M + W` to open the config, enable **Enable overlay**
   (you can bind a hotkey to it), and pick your block whitelist.

## Building from source

```bash
./gradlew build        # Windows: gradlew.bat build
```

Output: `build/libs/wemining-overlay-0.1.0.jar`.

The build uses the Fabric Loom plugin for the unobfuscated 26.x line (no `mappings` block,
`net.fabricmc.fabric-loom`, plain `implementation` dependencies). `libs/` must contain the
MaLiLib / Litematica / Mod Menu jars as `compileOnly` dependencies (they are not redistributed here).

## License

LGPL-3.0-or-later — see [LICENSE](LICENSE).
