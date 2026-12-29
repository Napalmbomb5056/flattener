# Flattener

A Minecraft bot that digs an area flat for you. Right-click two corners with a wooden hoe, check the red preview, click again, and it gets to work.

For **Minecraft Java 26.4.1** with **Fabric**. Client-side: you install it, the server doesn't.

> **Warning:** this mod digs and fights by itself. Many servers count that as cheating and may ban you. Ask the server owner first.

## What it does

- **Marks the area with a wooden hoe**, shows every block it will remove in red, and estimates how long it will take
- **Makes its own tools** from stone it digs and wood from your chests or nearby trees, and uses a shovel for dirt and a pickaxe for stone
- **Stores blocks in chests** you pick, or makes its own, and adds another when one is full
- **Defends itself** against monsters with critical hits and a shield. It never attacks players. You can turn fighting off
- **Looks after itself:** eats, puts on armor, and takes food and gear from chests when it needs them
- **Comes back after dying**, picks up its items and carries on (up to 3 times per start, unless you change it)
- **Leaves alone** chests, furnaces, signs, beds and bedrock inside the area

## Install

1. Install [Fabric](https://fabricmc.net/) for Minecraft 26.4.1, and put [Fabric API](https://modrinth.com/mod/fabric-api) in your `mods` folder.
2. Download both files from this repository's Releases page and put them in your `mods` folder:
   - `flattener-1.8.2.jar`
   - `baritone-fabric-26.4.1.jar` (a modified Baritone, see below)
3. Remove any other version of Baritone or Flattener.
4. Optional: install [Mod Menu](https://modrinth.com/mod/modmenu) to get a settings button in your mod list.

## Quick start

1. Hold a **wooden hoe** and right-click one corner, then the opposite corner. The lower of the two blocks sets the ground height.
2. Check the red preview and the time estimate in chat.
3. Optional: right-click a chest with the hoe to store blocks there.
4. Right-click the area again to start. Press the **Pause** key (or type `/flatten pause`) for a break, and again (or `/flatten resume`) to carry on. If you walk off while it's paused, it also carries on by itself when you come back near the area. A message above your hotbar shows how far away you are. `/flatten stop` ends the job.

You can change the pause key in Minecraft under Options > Controls > Key Binds. A paused job is forgotten when you close the game.

You need to be in survival mode with at least 8 free inventory slots. The largest area is 128 x 128 blocks.

Bring food and armor, and sleep in a bed nearby first. If you have a shield, keep your off hand empty and the bot will equip it.

## Wooden hoe controls

These work while the bot is stopped. You can use another item instead of the wooden hoe, see Settings.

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
| `/flatten pause`, `resume` | Take a break and carry on later in the same place |
| `/flatten pos1`, `pos2` | Set the corners without the hoe |
| `/flatten size <east-west> <north-south>` | Mark an area centred on you |
| `/flatten floor [y]` | Set the height you'll walk on |
| `/flatten gather` | Mark a gathering area with two right-clicks |
| `/flatten gather clear` | Remove the gathering area |
| `/flatten settings` | Open the settings screen |
| `/flatten schematic` | Use the area of your Litematica placement |
| `/flatten chest` | Pick the chest you're looking at |
| `/flatten chest block` | Blacklist the chest you're looking at, or undo it |
| `/flatten chest only` | Only use chests you picked, and ones the bot made |
| `/flatten chest any` | Also use other nearby chests when food or tools run out (default) |

Picked chests, the blacklist and the gathering area are saved in `config/flattener-chests.txt`.

## Settings

Open them from Mod Menu, or type `/flatten settings`.

| Setting | What it does | Default |
| --- | --- | --- |
| Selection item | The item you mark areas and chests with. Hold another item, open the screen and click the button | Wooden hoe |
| Chests | Use only chests you picked, or any nearby when food or tools run out | Any nearby |
| Clear chest blacklist | Empties the blacklist for the world and dimension you're in | |
| Fight monsters | When off, it only runs away and blocks, so monsters will often kill it at night | On |
| Hunt for food | Kills farm animals nearby when there's nothing left to eat | On |
| Return after dying | How many times it goes back for its items and carries on | 3 times |
| Pick up items | In the whole chunk, or only in and right next to your area | Whole chunk |
| Chop trees | Where it may chop trees when your chests have no wood: anywhere nearby, only in the gathering area, or never. Trees in the dig area are always removed | Anywhere |
| Mark gathering area | The place where it may chop trees. Shown in green while you hold the selection item | None |
| Explain actions | Says in chat what it's about to do, and why | Off |
| Show preview, Preview color | The colored blocks that show what will be removed | On, red |

They're saved in `config/flattener.properties`. The gathering area is saved with your chests, separately for each world and dimension.

## Known limits

- It can still die, especially to big groups of monsters.
- Creeper craters outside the marked area aren't filled in.
- It picks up any item lying in the chunks your area touches, even if someone else dropped it. Set "Pick up items" to "area only" to limit that.
- By default, it may take food or tools from chests nearby that aren't yours. Set "Chests" to "picked only" on shared servers.
- If it runs out of food, it may hunt farm animals, unless you turn that off. It skips babies and animals with a name tag.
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

To build Flattener itself, see `build.sh`. It needs a Java 25 JDK, the Minecraft jar, its libraries with Fabric Loader, Fabric API and Mod Menu, and the Baritone jar.

Not an official Minecraft product. Not approved by or associated with Mojang or Microsoft.
