# MarisSus

MarisSus is a Folia-safe suspect viewer plugin that aggregates live GrimAC data and TotemGuard data into one paged GUI.

## What It Handles

- Suspicious player overview in a single GUI
- Aggregated suspect list from GrimAC and TotemGuard
- Search by player name
- Sort by default score, newest flag, or oldest flag
- Check-based filtering
- Quick teleport to a suspect from the GUI
- Quick flag cleanup from the GUI
- Async worker pool for snapshot processing

## Requirements

- Paper / Folia 1.21+
- Java 21+
- GrimAC for Grim suspect data
- TotemGuard if you want TotemGuard suspect data

The plugin can run if only one hook is available.

## Installation

1. Put the plugin jar into `plugins`.
2. Install `GrimAC` and or `TotemGuard` depending on what data you want to display.
3. Start the server once.
4. Edit `config.yml`.
5. Restart the server.

## Quick Setup

1. Install `GrimAC`.
2. Start the server and confirm `/sus` opens with Grim data.
3. If you also use `TotemGuard`, install it and restart.
4. Tune `settings.max-workers`, cache TTL values, and GUI text in `config.yml`.
5. Give staff the required permissions.

## Commands

- `/sus` - Open the suspect GUI.
- `/sus search <player>` - Open the GUI filtered to one player.
- `/sus reload` - Reload plugin config and reinitialize hooks.

## Permission

- `marissus.use` - Open and use the suspect GUI.
- `marissus.reload` - Reload the plugin.

## GUI Flow

The suspect GUI supports:

- left click on a suspect to teleport to them
- right click on a suspect to clear flags for the selected check
- previous and next page buttons
- refresh button
- sort mode button
- check filter button

## What The GUI Shows

Each suspect entry includes:

- player name
- source plugin list
- check list
- total flags
- most recent flag time
- action hints for teleport and flag cleanup

## Configuration Notes

`config.yml` controls:

- worker count
- Grim live cache TTL
- TotemGuard cache TTL
- GUI title
- click, refresh, and teleport sounds
- all GUI item text and player-facing messages

## Hook Behavior

### GrimAC

MarisSus reads Grim suspect data through its Grim hook. If Grim is missing or not ready, that source is skipped.

### TotemGuard

MarisSus also merges TotemGuard suspect data when TotemGuard is present and ready.

## Files

- `config.yml` - Main settings, GUI text, and messages.
- `plugin.yml` - Bukkit command and permission metadata.

## Common Mistakes

- Installing neither GrimAC nor TotemGuard makes `/sus` unusable.
- Very small worker counts can make refresh feel sluggish on busy servers.
- Expecting offline suspects to remain visible is wrong: the plugin only shows online players present in the current snapshot.

## Notes

- This plugin is marked as Folia supported.
- If both hooks are unavailable, `/sus` refuses to open and returns the configured warning.