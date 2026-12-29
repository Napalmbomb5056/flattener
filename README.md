# Flattener

A Minecraft bot that digs an area flat for you. Right-click two corners with a wooden hoe, check the red preview, click again, and it gets to work.

For **Minecraft Java 26.4.1** with **Fabric**. Client-side: you install it, the server doesn't.

> **Warning:** this mod digs and fights by itself. Many servers count that as cheating and may ban you. Ask the server owner first.

## What it does

- **Marks the area with a wooden hoe**, shows every block it will remove in red, and estimates how long it will take
- **Makes its own tools** from wood and stone it finds, and uses a shovel for dirt and a pickaxe for stone
- **Stores blocks in chests** you pick, or makes its own, and adds another when one is full
- **Defends itself** against monsters with critical hits and a shield. It never attacks players
- **Looks after itself:** eats, puts on armor, and takes food and gear from chests when it needs them
- **Comes back after dying**, picks up its items and carries on (up to 3 times per start)
- **Leaves alone** chests, furnaces, signs, beds and bedrock inside the area

## Install

1. Install [Fabric](https://fabricmc.net/) for Minecraft 26.4.1, and put [Fabric API](https://modrinth.com/mod/fabric-api) in your `mods` folder.
2. Download both files from this repository's Releases page and put them in your `mods` folder:
   - `flattener-1.7.1.jar`
   - `baritone-fabric-26.4.1.jar` (a modified Baritone, see below)
3. Remove any other version of Baritone or Flattener.

## Quick start

1. Hold a **wooden hoe** and right-click one corner, then the opposite corner. The lower of the two blocks sets the ground height.
2. Check the red preview and the time estimate in chat.
3. Optional: right-click a chest with the hoe to store blocks there.
4. Right-click the area again to start. Type `/flatten stop` to take over.

You need to be in survival mode with at least 8 free inventory slots. The largest area is 128 x 128 blocks.

Bring food and armor, and sleep in a bed nearby first. If you have a shield, keep your off hand empty and the bot will equip it.

## Wooden hoe controls

These work while the bot is stopped.

| Action | What happens |
| --- | --- |
| Right-click two blocks | Marks the corners |
| Right-click the marked area | Starts digging |
| Sneak + right-click a block | Clears the selection |
| Right-click a chest or barrel | Picks it for storage, or unpicks it |
| Sneak + right-click a chest or barrel | Blacklists it, or takes it off the blacklist |

## Commands

| Command | What it does |
| --- | --- |
| `/flatten` | Shows help |
| `/flatten start`, `stop`, `status` | Start, stop, or see progress |
| `/flatten pos1`, `pos2` | Set the corners without the hoe |
| `/flatten size <east-west> <north-south>` | Mark an area centred on you |
| `/flatten floor [y]` | Set the height you'll walk on |
| `/flatten schematic` | Use the area of your Litematica placement |
| `/flatten chest` | Pick the chest you're looking at |
| `/flatten chest block` | Blacklist the chest you're looking at, or undo it |
| `/flatten chest only` | Only use chests you picked, and ones the bot made |
| `/flatten chest any` | Also use other nearby chests when food or tools run out (default) |

Picked chests and the blacklist are saved in `config/flattener-chests.txt`.

## Known limits

- It can still die, especially to big groups of monsters.
- Creeper craters outside the marked area aren't filled in.
- It picks up any item lying in the chunks your area touches, even if someone else dropped it.
- By default, it may take food or tools from chests nearby that aren't yours. Use `/flatten chest only` on shared servers.
- If it runs out of food, it may hunt farm animals. It skips babies and animals with a name tag.
- It has mostly been tested in single player.

## Made with AI

The ideas and in-game testing are mine. The code was written with Claude, an AI model by Anthropic.

## Baritone

Flattener relies on [Baritone](https://github.com/cabaletta/baritone) by cabaletta and its contributors for walking and digging. This project isn't affiliated with or endorsed by them, so please don't report problems with this version to them.

The included Baritone is modified: it was ported to Minecraft 26.4.1, and its digging and tool selection were changed. The changes were made in December 2026 and are all in [`baritone/baritone-26.4.1-changes.patch`](baritone/baritone-26.4.1-changes.patch). They apply to commit [`20d2eff`](https://github.com/cabaletta/baritone/tree/20d2eff1d41d8f8d116f70484bbbd50d1452bded) of the `26.3` branch:

```
git clone https://github.com/cabaletta/baritone.git
cd baritone
git checkout 20d2eff1d41d8f8d116f70484bbbd50d1452bded
git apply path/to/baritone-26.4.1-changes.patch
./gradlew :fabric:remapJar
```

The modified Baritone stays under its own license, the [GNU LGPL v3](baritone/LICENSE), which builds on the [GNU GPL v3](https://www.gnu.org/licenses/gpl-3.0.html). That license covers Baritone only, not Flattener.

To build Flattener itself, see `build.sh`. It needs a Java 25 JDK, the Minecraft jar, its libraries with Fabric Loader and Fabric API, and the Baritone jar.

Not an official Minecraft product. Not approved by or associated with Mojang or Microsoft.
