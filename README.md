# MC Icon Exporter (Fabric 26.3)

A lightweight client-side Fabric mod that renders every registered `minecraft:*` item using the game's real GUI `ItemRenderer` onto a transparent background and packages all PNGs into `mc_icons.zip`.

Designed for Minecraft websites, leaderboards, wikis, and stats dashboards that need consistent inventory-style icons (including 3D blocks, stairs, slabs, doors, chests, and multi-frame items like compasses).

## Features
- Renders every registered `minecraft:*` item from `BuiltInRegistries.ITEM`.
- Transparent background (`RGBA8_UNORM`) with real GUI lighting and 3D inventory models.
- Configurable resolution (`/exporticons` defaults to `64x64`; supports `16`–`256`).
- Batched GPU capture so all items export in a couple of seconds into a single `mc_icons.zip`.

## Requirements
- **Minecraft:** `26.3`
- **Fabric Loader:** `>= 0.20.1`
- **Fabric API:** `0.168.0+26.3` (or newer for `26.3`)
- **Java:** `21+`

## Usage
1. Place `mc-icon-exporter-1.0.0.jar` (plus Fabric API) in your `.minecraft/mods/` folder.
2. Join any singleplayer world or server.
3. Run `/exporticons` (or `/exporticons 64`, `/exporticons 128`, etc.).
4. Grab your archive from:
   ```text
   <minecraft-dir>/exports/mc_icons.zip
   ```
   Inside the zip, every item is stored as `item/<item_id>.png` (for example `item/acacia_stairs.png`, `item/compass.png`, `item/diamond_ore.png`).

## Building from Source
```bash
./gradlew build
```
The compiled mod JAR is written to `build/libs/mc-icon-exporter-<version>.jar`.

## License
MIT — see [LICENSE](LICENSE).
