package flattener;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.Settings;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalNear;
import baritone.api.schematic.ISchematic;
import baritone.api.selection.ISelection;
import baritone.api.utils.BetterBlockPos;
import java.util.*;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.StackedItemContents;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.*;
import net.minecraft.world.item.crafting.display.RecipeDisplayEntry;
import net.minecraft.world.item.crafting.display.SlotDisplayContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Decides what to do next: get wood, craft tools, dig, store, fill holes, eat. Baritone does the moving. */
public final class Bot {
    private static final int WORN_OUT = 10, WOOD_RANGE = 80;
    private static final Set<Item> BAD_FOOD = Set.of(Items.ROTTEN_FLESH, Items.SPIDER_EYE, Items.POISONOUS_POTATO,
        Items.PUFFERFISH, Items.CHICKEN, Items.SUSPICIOUS_STEW, Items.CHORUS_FRUIT, Items.GOLDEN_APPLE, Items.ENCHANTED_GOLDEN_APPLE);

    static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("Flattener");
    private final Minecraft mc = Minecraft.getInstance();
    private BlockPos corner1, corner2;
    private Integer floorY;
    private final List<BlockPos> chests = new ArrayList<>();
    private final Set<BlockPos> fullChests = new HashSet<>();
    private final Set<BlockPos> badTrees = new HashSet<>();
    private final Set<BlockPos> badChests = new HashSet<>();
    /** How many of each item belong to the player rather than the dig. Those are never stored. */
    private final Map<Item, Integer> own = new HashMap<>();
    private Map<Item, Integer> lastSeen = Map.of();
    private Level ownLevel;
    private int chestTries;
    private boolean finishing;

    private BlockPos hoeFirst;
    private Level hoeLevel;
    private boolean hoeReady = true;
    private ISelection outline;
    private final Highlight highlight = new Highlight();
    private boolean preview;
    /** Ticks per dug block, trips included. The first guess is what the test runs took. */
    private static final double FIRST_GUESS = 1200.0 / 55;
    private int startTick;
    private int restSince;
    private final Guard guard = new Guard(this::drawWeapon);

    private boolean running;
    private Level level;
    private BlockPos min, max;
    private int craftFails, lastSweep, stuckLeft, stuckSince, total, left, ticks, retries, bestLeft;
    private boolean filled, eating, warnedFull;
    private String doing = "";
    /** The multi-step job in progress. Returns true when finished. */
    private final ArrayDeque<Step> steps = new ArrayDeque<>();
    private int stepTicks;
    private final Map<Settings.Setting<?>, Object> savedSettings = new LinkedHashMap<>();

    private interface Step { boolean run(int tick); }

    // ---------------------------------------------------------------- commands

    void help() {
        say("Quick way: right-click two opposite corners with the " + Options.itemName() + ". The lower one is the ground height. Click once more to start.");
        say("1. Mark the area: /flatten size 47 25 (centred on you), or /flatten pos1 and pos2, or /flatten schematic");
        say("2. Stand at the height you want to walk on and type /flatten floor");
        say("3. Optional: right-click a chest with the " + Options.itemName() + " (or /flatten chest) to store blocks there. Otherwise I make one");
        say("4. /flatten start   (also: /flatten stop, /flatten pause, /flatten resume, /flatten status, /flatten settings)");
    }

    void corner(int n) {
        BlockPos p = mc.player.blockPosition();
        if (n == 1) corner1 = p; else corner2 = p;
        say("Corner " + n + " set at " + p.getX() + ", " + p.getZ() + ".");
        describe();
    }

    void size(int w, int l) {
        BlockPos p = mc.player.blockPosition();
        corner1 = p.offset(-(w / 2), 0, -(l / 2));
        corner2 = corner1.offset(w - 1, 0, l - 1);
        describe();
    }

    void fromSchematic() {
        try {
            if (!LitematicaBridge.available()) { say("Load and place a schematic in Litematica first."); return; }
            BlockPos[] box = LitematicaBridge.footprint();
            corner1 = box[0].offset(-1, 0, -1);
            corner2 = box[1].offset(1, 0, 1);
            floorY = box[0].getY();
            say("Using your Litematica placement, plus 1 block of space around it.");
            describe();
        } catch (Throwable t) {
            say("Couldn't read the Litematica placement. Use /flatten size instead.");
        }
    }

    void floor(Integer y) {
        floorY = y != null ? y : mc.player.blockPosition().getY();
        say("You'll be able to walk at Y " + floorY + ". Everything from there up gets dug out.");
        if (corner1 != null && corner2 != null) describe();
    }

    void addChest() {
        if (!(mc.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK
            || !isStorage(mc.level.getBlockState(hit.getBlockPos()))) {
            say("Look straight at a chest or barrel, then type it again.");
            return;
        }
        pick(hit.getBlockPos().immutable(), false);
    }

    final ChestRules rules = new ChestRules();
    private Level chestLevel;

    public List<BlockPos> pickedChests() { return List.copyOf(chests); }

    private void pick(BlockPos p, boolean toggle) {
        boolean had = chests.contains(p);
        if (had && toggle) chests.remove(p);
        if (!had) {
            if (rules.isBlocked(mc.level, p)) { rules.set(mc.level, p, false); say("That chest was on the blacklist, so I took it off."); }
            chests.add(p);
        }
        rules.savePicked(mc.level, chests);
        chestsChanged();
    }

    /** Puts a chest on the blacklist, or takes it off again. */
    public void toggleBlocked(BlockPos p) {
        boolean block = !rules.isBlocked(mc.level, p);
        boolean saved = rules.set(mc.level, p, block);
        if (block) { chests.removeAll(ChestRules.halves(mc.level, p)); rules.savePicked(mc.level, chests); }
        say((block ? "Blacklisted: I won't open the chest at " + p.toShortString() + ". Do it again to undo." : "The chest at " + p.toShortString() + " is off the blacklist.")
            + (saved ? "" : " (Couldn't save that, so it only lasts until you close the game.)"));
    }

    private boolean openSettings;

    /** Next tick, because the chat closes itself right after a command. */
    void openSettings() { openSettings = true; }

    void blockChest() {
        if (!(mc.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK
            || !isStorage(mc.level.getBlockState(hit.getBlockPos()))) {
            say("Look straight at a chest or barrel, then type it again.");
            return;
        }
        toggleBlocked(hit.getBlockPos().immutable());
    }

    void onlyPicked(boolean on) {
        boolean saved = rules.setOnly(on);
        say((on ? "I'll only use chests you picked (and ones I make myself)." + (chests.isEmpty() ? " You haven't picked any yet: right-click one with the " + Options.itemName() + "." : "")
            : "I'll use your picked chests first, and other chests nearby if I really need food or tools. Never blacklisted ones.")
            + (saved ? "" : " (Couldn't save that, so it only lasts until you close the game.)"));
    }

    private void chestsChanged() {
        fullChests.clear();
        badChests.clear();
        warnedFull = false;
        say("Blocks will go in " + (chests.isEmpty() ? "a chest I make myself." : chests.size() + " chest(s) you picked. When they're full I'll add more next to them."));
    }

    private static boolean isStorage(BlockState s) {
        return s.getBlock() instanceof ChestBlock || s.getBlock() instanceof BarrelBlock;
    }

    /** Returns true when the click was used for marking, so the hoe does nothing else. */
    boolean hoeClick(BlockPos hit) {
        if (running || resume) return false; // the bot itself clicks tables and chests
        if (!hoeReady) return true; // button still held from the last click
        hoeReady = false;
        BlockPos p = hit.immutable();
        if (mc.player.isShiftKeyDown()) {
            if (marking) { marking = false; say("Cancelled."); return true; }
            if (isStorage(mc.level.getBlockState(p))) toggleBlocked(p); else stop("Selection cleared.");
            return true;
        }
        if (marking) { gatherClick(p); return true; }
        if (isStorage(mc.level.getBlockState(p))) {
            pick(p, true);
            return true;
        }
        if (preview && level == mc.level && near(p)) { start(); return true; }
        if (hoeFirst == null || hoeLevel != mc.level) {
            clearPreview();
            hoeFirst = p;
            hoeLevel = mc.level;
            outline(p, p);
            say("First corner set. Now right-click the opposite corner. (Sneak + right-click clears it.)");
            return true;
        }
        BlockPos a = hoeFirst;
        hoeFirst = null;
        outline(null, null);
        if (Math.abs(a.getX() - p.getX()) >= 128 || Math.abs(a.getZ() - p.getZ()) >= 128) {
            say("That's too big, 128 blocks a side is the most. Mark it again.");
            return true;
        }
        corner1 = a;
        corner2 = p;
        floorY = Math.min(a.getY(), p.getY()) + 1; // the lower clicked block stays as the ground
        preview();
        return true;
    }

    private boolean near(BlockPos p) {
        return p.getX() >= min.getX() - 8 && p.getX() <= max.getX() + 8 && p.getZ() >= min.getZ() - 8 && p.getZ() <= max.getZ() + 8;
    }

    /** Works out the box to dig from the corners and floor. */
    private boolean measure() {
        level = mc.level;
        int x0 = Math.min(corner1.getX(), corner2.getX()), x1 = Math.max(corner1.getX(), corner2.getX());
        int z0 = Math.min(corner1.getZ(), corner2.getZ()), z1 = Math.max(corner1.getZ(), corner2.getZ());
        int top = floorY;
        for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) {
            if (!mc.level.hasChunk(x >> 4, z >> 4)) { say("Part of the area is too far away. Stand nearer the middle."); return false; }
            top = Math.max(top, level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1);
        }
        min = new BlockPos(x0, floorY, z0);
        max = new BlockPos(x1, top, z1);
        total = left = count();
        return true;
    }

    private void preview() {
        clearPreview();
        if (!measure()) return;
        preview = true;
        startTick = ticks;
        highlight.update(level, min, max);
        outline(min, max);
        say((Options.preview ? Options.color.label() + " = will be removed: " : "Will be removed: ") + total + " blocks in " + (max.getX() - min.getX() + 1) + " x " + (max.getZ() - min.getZ() + 1)
            + ". Estimated time: " + eta() + ".");
        say("Right-click the area again with the " + Options.itemName() + " (or type /flatten start) to dig. Sneak + right-click cancels.");
    }

    private void clearPreview() {
        preview = false;
        hoeFirst = null;
        highlight.clear();
        outline(null, null);
    }

    /** Starts from a typical speed and leans on the real one more with every block dug. */
    private String eta() {
        int dug = Math.max(0, total - left);
        double perBlock = (Math.max(0, ticks - startTick) + FIRST_GUESS * 100) / (dug + 100);
        long minutes = Math.round(left * perBlock / 1200);
        if (minutes < 1) return "under a minute";
        return "about " + (minutes < 60 ? minutes + " min" : minutes / 60 + " h " + minutes % 60 + " min");
    }

    /** Draws the marked box in the world, using Baritone's selection outline. */
    private void outline(BlockPos a, BlockPos b) {
        var manager = baritone().getSelectionManager();
        if (outline != null) manager.removeSelection(outline);
        outline = a == null ? null : manager.addSelection(BetterBlockPos.from(a), BetterBlockPos.from(b));
    }

    private void describe() {
        if (corner1 == null || corner2 == null) { say("Now set the other corner."); return; }
        if (floorY == null) { say("Now stand at floor height and type /flatten floor."); return; }
        if (!running) preview();
    }

    void start() {
        if (corner1 == null || corner2 == null || floorY == null) { say("Mark the area and floor first:"); help(); return; }
        if (mc.gameMode.getPlayerMode() != net.minecraft.world.level.GameType.SURVIVAL) { say("You need to be in survival mode."); return; }
        if (resume) endTrip();
        deaths = 0;
        if (running) stop("Restarting.");
        clearPreview();
        if (!measure()) return;
        // Saved chests that were taken away in the meantime
        if (chests.removeIf(c -> level.hasChunk(c.getX() >> 4, c.getZ() >> 4) && !isStorage(level.getBlockState(c)))) rules.savePicked(level, chests);
        bestLeft = lastSweep = total;
        filled = eating = warnedFull = false;
        retries = craftFails = 0;
        startTick = stuckSince = ticks;
        steps.clear();
        fullChests.clear();
        badChests.clear();
        badTrees.clear();
        noWood.clear();
        noWoodUntil = 0;
        lastExplained = "";
        marking = false;
        finishing = ironTried = warnedFood = false;
        broken.clear();
        skipped.clear();
        checked.clear();
        chestTries = 0;
        rememberOwnItems();
        int room = freeSlots();
        for (boolean x : storable()) if (x) room++;
        if (room < 8) {
            say("Your inventory is too full. Free up " + (8 - room) + " more slot(s) so I can craft and collect, then start again.");
            return;
        }
        applySettings();
        running = true;
        outline(min, max);
        highlight.update(level, min, max);
        say((paused ? "Carrying on: " : "Starting: ") + total + " blocks to dig, " + eta() + ". Type /flatten stop to take over" + (paused ? "." : ", or /flatten pause for a break."));
        paused = false;
        if (chests.isEmpty()) say("No chest picked, so I'll make one for the blocks I collect.");
    }

    private Map<Item, Integer> itemCounts() {
        Map<Item, Integer> m = new HashMap<>();
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getItem(i);
            if (!s.isEmpty()) m.merge(s.getItem(), s.getCount(), Integer::sum);
        }
        return m;
    }

    /** Things collected in an earlier run stay "collected"; only what was added since then is the player's. */
    private void rememberOwnItems() {
        if (ownLevel != level) { own.clear(); lastSeen = Map.of(); ownLevel = level; }
        Map<Item, Integer> now = itemCounts();
        own.keySet().retainAll(now.keySet());
        now.forEach((item, n) -> own.put(item, Math.min(n, own.getOrDefault(item, 0) + Math.max(0, n - lastSeen.getOrDefault(item, 0)))));
        lastSeen = now;
    }

    private boolean resume;
    private BlockPos diedAt;
    private int deaths, resumeTicks, tries, arrived;

    /** After a death: respawn, walk back, pick everything up and start again on what is left. */
    private void comeBack() {
        LocalPlayer p = mc.player;
        if (p == null || mc.level == null) { endTrip(); return; }
        int t = ++resumeTicks;
        if (p.isDeadOrDying()) { if (t % 40 == 0) p.respawn(); return; }
        if (mc.level != level) { endTrip(); say("I respawned in another dimension, so I can't walk back. The items are at " + diedAt.toShortString() + "."); return; }
        if (savedSettings.isEmpty()) { applySettings(); hands(false); t = resumeTicks = 0; } // no digging through buildings on the way
        if (guard.tick(p) == Guard.State.RESTING) guard.skipRest();
        else if (guard.state() != Guard.State.CALM) return;
        if (t % 20 == 0) p.sendOverlayMessage(Component.literal("Flattener - walking back to " + diedAt.toShortString()));
        if (arrived == 0) {
            if (p.blockPosition().distSqr(diedAt) <= 12) { arrived = t; baritone().getPathingBehavior().cancelEverything(); return; }
            if (t % 40 != 5 || baritone().getCustomGoalProcess().isActive()) return;
            if (tries++ >= 5) { endTrip(); say("I can't find a way back. The items are at " + diedAt.toShortString() + ". Go there and type /flatten start."); return; }
            baritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(diedAt, 2));
            return;
        }
        boolean lying = false;
        for (var e : mc.level.entitiesForRendering()) if (e instanceof ItemEntity i && i.blockPosition().distSqr(diedAt) < 200) { lying = true; break; }
        if (t - arrived < 30 || (lying && t - arrived < 400)) {
            if (lying && !baritone().getFollowProcess().isActive()) fetch(i -> i.blockPosition().distSqr(diedAt) < 200);
            return;
        }
        int n = deaths;
        endTrip();
        start();
        deaths = n;
    }

    private void endTrip() {
        resume = false;
        guard.reset();
        baritone().getPathingBehavior().cancelEverything();
        restoreSettings();
    }

    // ---- pausing: the player gets everything back, and we remember where we were
    private boolean paused, pausedTrip;
    private BlockPos pausedCorner1, pausedCorner2;
    private int pausedFloor, pausedTotal, pausedElapsed;
    private Level pausedLevel;

    private boolean wentAway;
    public boolean isPaused() { return paused; }

    /** Once the player has walked off, coming back near the area is enough to carry on. */
    private void watchForReturn() {
        LocalPlayer p = mc.player;
        if (p == null || mc.level == null) return;
        if (++pausedTicks % 20 == 1) p.sendOverlayMessage(Component.literal(pausedMessage()));
        if (p.isDeadOrDying() || mc.level != pausedLevel || mc.gui.screen() != null) return;
        double away = awayFromArea(p);
        if (away > 16) wentAway = true;
        else if (wentAway && away <= 8) { wentAway = false; unpause(); }
    }

    private int pausedTicks;

    /** Stays above the hotbar for as long as we're paused. */
    public String pausedMessage() {
        String where = pausedTrip ? "the place where you died" : "the area";
        if (mc.level != pausedLevel) return "Flattener paused - go back to the dimension you were digging in";
        if (!wentAway) return "Flattener paused - press " + FlattenerMod.PAUSE_KEY.getTranslatedKeyMessage().getString() + " to carry on";
        return "Flattener paused - come back to " + where + " to carry on (" + (int) Math.ceil(awayFromArea(mc.player)) + " blocks away)";
    }

    /** Blocks between the player and the edge of the area, or the place to walk back to. */
    private double awayFromArea(LocalPlayer p) {
        BlockPos a = pausedTrip ? diedAt : BlockPos.min(pausedCorner1, pausedCorner2), b = pausedTrip ? diedAt : BlockPos.max(pausedCorner1, pausedCorner2);
        double dx = Math.max(0, Math.max(a.getX() - p.getX(), p.getX() - b.getX() - 1)), dz = Math.max(0, Math.max(a.getZ() - p.getZ(), p.getZ() - b.getZ() - 1));
        return Math.max(dx, dz);
    }

    void togglePause() { if (paused) unpause(); else pause(); }

    void pause() {
        if (paused) { say("Already paused. Type /flatten resume to carry on."); return; }
        if (!running && !resume) { say("I'm not doing anything right now."); return; }
        pausedTrip = resume;
        pausedLevel = level;
        pausedCorner1 = corner1;
        pausedCorner2 = corner2;
        pausedFloor = floorY;
        pausedTotal = total;
        pausedElapsed = ticks - startTick;
        stop("Paused. To carry on, press " + FlattenerMod.PAUSE_KEY.getTranslatedKeyMessage().getString() + " or type /flatten resume. If you walk off, I'll carry on when you come back.");
        paused = true;
        wentAway = false;
        pausedTicks = 0;
    }

    void unpause() {
        if (!paused) { say("I'm not paused."); return; }
        if (mc.level != pausedLevel) { say("Go back to where I was digging first, then resume."); return; }
        if (pausedTrip) { // was walking back after dying
            paused = false;
            resume = true;
            resumeTicks = tries = arrived = 0;
            say("Carrying on: walking back to the items.");
            return;
        }
        corner1 = pausedCorner1;
        corner2 = pausedCorner2;
        floorY = pausedFloor;
        int n = deaths;
        start(); // stays paused if that isn't possible yet, and says why
        if (!running) return;
        deaths = n;
        total = Math.max(pausedTotal, left);
        startTick = ticks - pausedElapsed;
    }

    void stop(String why) {
        paused = false;
        if (resume) endTrip();
        clearPreview();
        if (running) {
            if (mc.player != null && !mc.player.isDeadOrDying()) lastSeen = itemCounts();
            running = false;
            steps.clear();
            mc.options.keyUse.setDown(false);
            guard.reset();
            baritone().getPathingBehavior().cancelEverything();
            if (mc.player != null && mc.player.containerMenu != mc.player.inventoryMenu) mc.player.closeContainer();
            restoreSettings();
        }
        say(why);
    }

    void status() {
        if (paused) { say("Paused. Type /flatten resume to carry on."); return; }
        if (!running) { say("Not running."); describe(); return; }
        left = count();
        say(percent() + "% done, " + left + " blocks left, " + eta() + ". Now: " + doing + ".");
    }

    public boolean isRunning() { return running || resume; }
    public boolean isPreviewing() { return preview; }
    public String guardState() { return guard.state() + " hits=" + guard.hits + " crits=" + guard.crits + " blocks=" + guard.blocks; }
    public List<BlockPos> chestList() { return List.copyOf(chests); }
    public void testCorner(int n) { corner(n); }
    public int highlighted() { return highlight.size(); }

    // ---------------------------------------------------------------- main loop

    void tick() {
        if (openSettings) { openSettings = false; mc.gui.setScreen(new SettingsScreen(null)); }
        if (!mc.options.keyUse.isDown()) hoeReady = true;
        if (mc.level != chestLevel) { // joined a world or changed dimension: bring back the chests picked there
            chestLevel = mc.level;
            marking = false;
            chests.clear();
            if (mc.level != null) chests.addAll(rules.picked(mc.level));
        }
        if (mc.player != null && mc.level == level) highlight.draw(mc.player.getEyePosition());
        if (mc.player != null && mc.level != null) drawGather();
        if (preview && mc.level != level) clearPreview();
        if (paused) watchForReturn();
        if (resume) { comeBack(); return; }
        if (!running) return;
        LocalPlayer p = mc.player;
        if (p == null || mc.level != level) {
            running = false;
            clearPreview();
            steps.clear();
            mc.options.keyUse.setDown(false);
            guard.reset();
            restoreSettings();
            return;
        }
        if (p.isDeadOrDying()) {
            BlockPos at = p.blockPosition();
            boolean again = ++deaths <= Options.comebacks;
            stop(again ? "I died. Going back for the items, then I'll carry on. /flatten stop cancels." : "I died" + (deaths > 1 ? " " + deaths + " times" : "") + ", so I stopped. The items are at " + at.toShortString() + ".");
            if (again) { resume = true; diedAt = at; resumeTicks = tries = arrived = 0; }
            return;
        }
        ticks++;
        if (ticks % 10 == 3 && steps.isEmpty()) toolsToHotbar();
        if (ticks % 20 == 1 && steps.isEmpty()) equipShield();
        if (ticks % 20 == 11 && steps.isEmpty()) wearArmor();
        if (ticks % 100 == 0) { left = count(); highlight.update(level, min, max); lastSeen = itemCounts(); }
        if (ticks % 20 == 0) p.sendOverlayMessage(Component.literal("Flattener " + percent() + "%  -  " + doing + (left > 0 ? "  -  " + eta() + " left" : "")));

        if (defend(p)) return;
        if (eat()) return;
        if (!steps.isEmpty()) {
            Step s = steps.peek();
            if (s.run(stepTicks++) && running && steps.peek() == s) { steps.poll(); stepTicks = 0; }
            return;
        }
        if (ticks % 20 == 7) checkChests();
        if (freeSlots() <= 3 && store()) return;
        if (rescue()) return;
        // The server can briefly show a tool as missing while it moves between slots, so wait a second first.
        lackTicks = picks() == 0 || shovels() == 0 ? lackTicks + 1 : 0;
        boolean sure = lackTicks == 0 || lackTicks > 20;
        if (sure && (supply() || craftIron())) return;
        guard.hunting = Options.hunt && !own(this::good) && p.getFoodData().getFoodLevel() <= 14;
        if (sure && needTools()) { getTools(); return; }
        if (lastSweep - left >= 150 || (left == 0 && lastSweep > 0)) { skipped.clear(); sweep(); return; }
        dig();
    }

    /** Monsters and wounds come before work. Returns true while that keeps us busy. */
    private boolean defend(LocalPlayer p) {
        Guard.State before = guard.state(), s = guard.tick(p);
        if (s == Guard.State.CALM) {
            if (guard.caught) { guard.caught = false; collectFood(); }
            return false;
        }
        stuckSince++;
        if (before == Guard.State.CALM && p.containerMenu != p.inventoryMenu) {
            abandon(); // close the chest or table; the job starts over afterwards
            guard.freeHandsAfter();
            settings().allowInventory.value = true;
        }
        if (s != Guard.State.RESTING) {
            if (eating) { eating = false; mc.options.keyUse.setDown(false); }
            restSince = ticks;
            doing = s == Guard.State.FIGHTING ? "fighting" : "running from danger";
            explain(s == Guard.State.FIGHTING ? "Fighting." : "Running away: something dangerous is close.");
            return true;
        }
        if (eat()) { restSince = ticks; return true; }
        doing = "healing";
        explain("Resting: I'm hurt.");
        boolean canHeal = p.getFoodData().getFoodLevel() >= 18;
        if (!canHeal && countItems(this::edible) > 0 && ticks - restSince < 20 * 20) return true; // landing, or a bite that got interrupted
        if (canHeal && ticks - restSince < 20 * 90) return true;
        // Nothing to eat: look in chests, then hunt, then carry on carefully.
        if (steps.isEmpty() && supply()) { guard.skipRest(); return false; }
        guard.hunting = Options.hunt;
        if (p.getHealth() <= 4) { stop("Almost dead and I can't find any food, so I stopped. Bring some, then /flatten start."); return true; }
        if (!warnedFood) { warnedFood = true; say(Options.hunt ? "No food left. I'll hunt animals if I see any and keep going." : "No food left. I'll keep going, but I can't heal."); }
        guard.skipRest();
        return true;
    }

    /** Puts a shield from the backpack in the free off hand. */
    /** Baritone only digs with what is in the hotbar, so bring a shovel, pickaxe or axe there if it's in the backpack. */
    private int lackTicks;

    private void toolsToHotbar() {
        if (mc.player.containerMenu != mc.player.inventoryMenu || !mc.player.inventoryMenu.getCarried().isEmpty()) return;
        var inv = mc.player.getInventory();
        for (var tag : List.of(ItemTags.SHOVELS, ItemTags.PICKAXES, ItemTags.AXES)) {
            int from = -1;
            boolean ready = false;
            for (int i = 0; i < 36; i++) {
                ItemStack s = inv.getItem(i);
                if (!s.is(tag) || !usable(s)) continue;
                if (i < 9) { ready = true; break; }
                if (from < 0) from = i;
            }
            if (ready || from < 0) continue;
            int to = hotbarSpot();
            if (to < 0) return;
            LOG.info("moving {} from backpack {} to hotbar {}", inv.getItem(from), from, to);
            press(mc.player.inventoryMenu, from, to, ContainerInput.SWAP); // backpack slots have the same number in this menu
            return;
        }
    }

    /** An empty slot, else something that isn't a tool or food, else a spare tool. Slots 1 and 9 are Baritone's. */
    private int hotbarSpot() {
        var inv = mc.player.getInventory();
        for (int i = 1; i < 8; i++) if (inv.getItem(i).isEmpty()) return i;
        for (int i = 7; i > 0; i--) if (!inv.getItem(i).isDamageableItem() && !inv.getItem(i).has(DataComponents.FOOD)) return i;
        for (int i = 7; i > 0; i--) {
            ItemStack s = inv.getItem(i);
            if (s.is(ItemTags.HOES) || !usable(s)) return i;
            for (var tag : List.of(ItemTags.SHOVELS, ItemTags.PICKAXES, ItemTags.AXES, ItemTags.SWORDS))
                if (s.is(tag)) for (int k = 0; k < 9; k++) if (k != i && inv.getItem(k).is(tag) && usable(inv.getItem(k))) return i;
        }
        return -1;
    }

    private void equipShield() {
        if (!mc.player.getOffhandItem().isEmpty() || mc.player.containerMenu != mc.player.inventoryMenu) return;
        int slot = findSlot(mc.player.inventoryMenu, s -> s.is(Items.SHIELD));
        if (slot >= 0) press(mc.player.inventoryMenu, slot, 40, ContainerInput.SWAP);
    }

    private void drawWeapon() {
        if (hold(s -> s.is(ItemTags.SWORDS) && usable(s)) || hold(s -> s.is(ItemTags.AXES) && usable(s))) return;
        hold(s -> s.is(ItemTags.PICKAXES) && usable(s));
    }

    private void then(Step s) { steps.add(s); }

    private void abandon() {
        LOG.info("step given up after {} ticks while {} (screen {})", stepTicks, doing, mc.player.containerMenu.getClass().getSimpleName());
        steps.clear();
        stepTicks = 0;
        hands(true);
        baritone().getPathingBehavior().cancelEverything();
        if (mc.player.containerMenu != mc.player.inventoryMenu) mc.player.closeContainer();
    }

    // ---------------------------------------------------------------- digging

    private void dig() {
        var builder = baritone().getBuilderProcess();
        if (left != stuckLeft) { stuckLeft = left; stuckSince = ticks; }
        if (builder.isActive() && !builder.isPaused() && ticks - stuckSince < 20 * 30) return;
        if (builder.isActive() && !builder.isPaused()) LOG.info("no progress for 30 s at {}, restarting the dig", mc.player.blockPosition());
        stuckSince = ticks;
        if (builder.isActive()) baritone().getPathingBehavior().cancelEverything();
        left = count();
        if (left > 0) {
            if (left < bestLeft) { bestLeft = left; retries = 0; }
            if (retries++ > 5) { stop("I can't reach the last " + left + " blocks (often water or lava). The rest is done."); return; }
            doing = "digging";
            explain("Digging.");
            set(settings().buildInLayers, true);
            boolean solid = false;
            for (BlockPos q : BlockPos.betweenClosed(min, max)) if (Area.needsDigging(level, q) && !Area.fallsOff(level.getBlockState(q))) { solid = true; break; }
            // Without the trunk, wild leaves vanish on their own, so they come last.
            builder.build("flatten", Area.dig(level, min, max, solid && retries < 4), min);
            return;
        }
        BlockPos a = min.below(), b = new BlockPos(max.getX(), min.getY() - 1, max.getZ());
        int holes = 0;
        for (BlockPos q : BlockPos.betweenClosed(a, b)) if (Area.needsFilling(level, q)) holes++;
        if (holes > 0 && !filled) {
            if (countItems(s -> s.getItem() instanceof BlockItem i && Area.isFill(i.getBlock())) == 0) {
                stop("Dug flat! " + holes + " holes are left in the floor and I have no dirt or stone to fill them.");
                return;
            }
            if (holes < bestLeft || bestLeft == 0) { bestLeft = holes; retries = 0; }
            if (retries++ > 5) filled = true;
            doing = "filling holes in the floor";
            explain("Filling holes in the floor.");
            set(settings().buildInLayers, false);
            builder.build("fill", Area.fill(a, b), a);
            return;
        }
        finishing = true; // nothing needs to be kept back any more
        if (store()) return;
        stop(holes == 0 ? "Done! The area is flat." : "Done, except for " + holes + " holes I couldn't fill.");
    }

    private final Map<BlockPos, Integer> broken = new HashMap<>(); // our chests that got destroyed, and when
    private final Set<Integer> skipped = new HashSet<>(); // drops we couldn't get to this round
    private int rescues;

    /** Goes after exactly these items. Baritone's own pickup command takes everything in sight, however far away. */
    private void fetch(Predicate<ItemEntity> which) {
        baritone().getFollowProcess().follow(e -> e instanceof ItemEntity i && which.test(i));
    }

    /** Drops in the area, in the chunks it lies in, or around one of our chests that was destroyed. */
    private boolean wanted(ItemEntity i) {
        BlockPos p = i.blockPosition();
        if (skipped.contains(i.getId())) return false;
        if (spilled(p)) return true;
        if (p.getY() < min.getY() - 4 || p.getY() > max.getY() + 6) return false;
        boolean near = p.getX() >= min.getX() - 4 && p.getX() <= max.getX() + 4 && p.getZ() >= min.getZ() - 4 && p.getZ() <= max.getZ() + 4;
        return near || Options.wholeChunk && (p.getX() >> 4 >= min.getX() >> 4 && p.getX() >> 4 <= max.getX() >> 4 && p.getZ() >> 4 >= min.getZ() >> 4 && p.getZ() >> 4 <= max.getZ() >> 4);
    }

    private boolean spilled(BlockPos p) {
        for (BlockPos c : broken.keySet()) if (c.distSqr(p) <= 100) return true;
        return false;
    }

    private void checkChests() {
        chests.removeIf(c -> {
            if (!mc.level.hasChunk(c.getX() >> 4, c.getZ() >> 4) || isStorage(level.getBlockState(c))) return false;
            broken.put(c, ticks);
            rescues = 0;
            say("A chest got destroyed at " + c.toShortString() + ". Picking up what was in it.");
            return true;
        });
        rules.savePicked(level, chests);
        broken.values().removeIf(t -> ticks - t > 20 * 300); // dropped items are gone after 5 minutes
    }

    /** Spilled chest contents don't wait for the next round of picking up. */
    private boolean rescue() {
        if (broken.isEmpty() || rescues >= 8) return false;
        for (var e : mc.level.entitiesForRendering())
            if (e instanceof ItemEntity i && !skipped.contains(i.getId()) && spilled(i.blockPosition())) { rescues++; sweep(); return true; }
        return false;
    }

    /** Walks over dropped blocks in and around the area while there is somewhere to put them. */
    private void sweep() {
        lastSweep = left;
        baritone().getPathingBehavior().cancelEverything();
        doing = "picking up blocks";
        explain("Picking up dropped blocks.");
        then(new Step() {
            int count = -1, since;
            @Override public boolean run(int t) {
                int now = 0;
                for (var e : mc.level.entitiesForRendering()) if (e instanceof ItemEntity i && wanted(i)) now++;
                if (now != count || baritone().getPathingBehavior().isPathing()) { count = now; since = t; }
                if (now > 0 && freeSlots() > 2 && t - since < 100 && t < 20 * 45) {
                    if (t % 20 == 0 && !baritone().getFollowProcess().isActive()) fetch(i -> wanted(i));
                    return false;
                }
                // What is left can't be reached yet. Leave it until the next round.
                if (freeSlots() > 2) for (var e : mc.level.entitiesForRendering()) if (e instanceof ItemEntity i && wanted(i)) skipped.add(i.getId());
                baritone().getPathingBehavior().cancelEverything();
                return true;
            }
        });
    }

    private int count() {
        int n = 0;
        for (BlockPos q : BlockPos.betweenClosed(min, max)) if (Area.isWork(level, q, min.getY())) n++;
        return n;
    }

    private int percent() { return total == 0 ? 100 : Math.max(0, (int) (100L * (total - left) / total)); }

    // ---------------------------------------------------------------- tools

    private boolean usable(ItemStack s) { return cheap(s) || s.getMaxDamage() - s.getDamageValue() > WORN_OUT; }
    /** Plain wooden and stone tools are used until they break, so worn ones don't pile up. Same rule as in Baritone's ToolSet. */
    private static boolean cheap(ItemStack s) {
        return !s.isEnchanted() && (s.is(Items.WOODEN_PICKAXE) || s.is(Items.WOODEN_SHOVEL) || s.is(Items.STONE_PICKAXE) || s.is(Items.STONE_SHOVEL)
            || s.is(Items.WOODEN_SWORD) || s.is(Items.STONE_SWORD));
    }
    private int picks() { return countItems(s -> s.is(ItemTags.PICKAXES) && usable(s)); }
    private int goodPicks() { return countItems(s -> s.is(ItemTags.PICKAXES) && usable(s) && !s.is(Items.WOODEN_PICKAXE)); }
    private int shovels() { return countItems(s -> s.is(ItemTags.SHOVELS) && usable(s)); }
    private int swords() { return countItems(s -> s.is(ItemTags.SWORDS) && usable(s)); }
    private int stone() { return countItems(s -> s.is(ItemTags.STONE_TOOL_MATERIALS)); }
    private int logs() { return countItems(s -> s.is(ItemTags.LOGS)); }
    private int planks() { return countItems(s -> s.is(ItemTags.PLANKS)); }
    private int sticks() { return countItems(s -> s.is(Items.STICK)); }

    private boolean needTools() {
        if (left == 0 || ticks < noWoodUntil) return false;
        return picks() == 0 || shovels() == 0 || (goodPicks() == 0 && stone() >= 10)
            || (swords() == 0 && stone() >= 12);
    }

    private void getTools() {
        baritone().getPathingBehavior().cancelEverything();
        LOG.info("need tools: picks={} good={} shovels={} stone={} logs={} planks={} sticks={}", picks(), goodPicks(), shovels(), stone(), logs(), planks(), sticks());
        boolean stoneTier = stone() >= 10;
        int newPicks = stoneTier ? Math.max(0, 3 - goodPicks()) : picks() == 0 ? 1 : 0;
        int newShovels = shovels() == 0 ? 1 : 0;
        int newSwords = stoneTier && swords() == 0 && stone() >= 3 * newPicks + newShovels + 2 ? 1 : 0;
        int needSticks = 2 * (newPicks + newShovels) + newSwords;
        boolean table = countItems(s -> s.is(Items.CRAFTING_TABLE)) > 0 || nearbyTable() != null;
        int needPlanks = (table ? 0 : 4) + (stoneTier ? 0 : 3 * newPicks + newShovels)
            + (sticks() >= needSticks ? 0 : 2 * ((needSticks - sticks() + 3) / 4));
        String what = newPicks > 0 ? "a pickaxe" : newShovels > 0 ? "a shovel" : "a sword";
        if (planks() + 4 * logs() < needPlanks) { if (!getWood(needPlanks, what, true)) noWoodForTools(); return; }
        explain("Making tools: I need " + what + ".");

        doing = "crafting tools";
        settings().allowInventory.value = false; // keep Baritone from shuffling items while we craft
        for (int have = planks(); have < needPlanks; have += 4) craft(false, is(ItemTags.PLANKS));
        for (int have = sticks(); have < needSticks; have += 4) craft(false, s -> s.is(Items.STICK));
        if (!table) craft(false, s -> s.is(Items.CRAFTING_TABLE));
        BlockPos[] at = openTable();
        Predicate<ItemStack> pick = s -> s.is(stoneTier ? Items.STONE_PICKAXE : Items.WOODEN_PICKAXE);
        Predicate<ItemStack> shovel = s -> s.is(stoneTier ? Items.STONE_SHOVEL : Items.WOODEN_SHOVEL);
        for (int i = 0; i < newPicks; i++) craft(true, pick);
        for (int i = 0; i < newShovels; i++) craft(true, shovel);
        if (newSwords > 0) craft(true, s -> s.is(Items.STONE_SWORD));
        leaveTable(at);
    }

    /** Puts a crafting table down if none is near, and opens it. */
    private BlockPos[] openTable() {
        BlockPos[] at = new BlockPos[1];
        then(t -> {
            at[0] = nearbyTable();
            if (at[0] != null) return true;
            if (t > 100) { say("I couldn't find room for a crafting table, trying again."); abandon(); return false; }
            if (t % 10 == 0) placeTable();
            return false;
        });
        then(t -> {
            if (mc.player.containerMenu instanceof CraftingMenu) return true;
            if (t > 100) { abandon(); return false; }
            if (t % 20 == 0) click(at[0]);
            return false;
        });
        return at;
    }

    private void leaveTable(BlockPos[] at) {
        then(t -> {
            mc.player.closeContainer();
            settings().allowInventory.value = true;
            craftFails = 0;
            return true;
        });
        // Take the table along, so one table lasts the whole job.
        then(t -> { harvest(Set.of(at[0]), s -> s.is(Items.CRAFTING_TABLE)); return true; });
    }

    private BlockPos nearbyTable() {
        BlockPos p = mc.player.blockPosition();
        for (BlockPos q : BlockPos.betweenClosed(p.offset(-3, -2, -3), p.offset(3, 2, 3)))
            if (level.getBlockState(q).is(Blocks.CRAFTING_TABLE)) return q.immutable();
        return null;
    }

    private void placeTable() {
        if (!hold(s -> s.is(Items.CRAFTING_TABLE))) return;
        BlockPos p = mc.player.blockPosition();
        List<BlockPos> spots = new ArrayList<>();
        for (BlockPos q : BlockPos.betweenClosed(p.offset(-2, -1, -2), p.offset(2, 1, 2))) {
            if (!level.getBlockState(q).canBeReplaced() || !level.getFluidState(q).isEmpty()) continue;
            if (!level.getBlockState(q.below()).isCollisionShapeFullBlock(level, q.below())) continue;
            if (new net.minecraft.world.phys.AABB(q).intersects(mc.player.getBoundingBox())) continue;
            spots.add(q.immutable());
        }
        spots.stream().min(Comparator.comparingDouble(q -> q.distSqr(p))).ifPresent(q -> mc.gameMode.useItemOn(mc.player,
            InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(q.below()).add(0, 0.5, 0), Direction.UP, q.below(), false)));
    }

    private void click(BlockPos q) {
        mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND,
            new BlockHitResult(Vec3.atCenterOf(q).add(0, 0.5, 0), Direction.UP, q, false));
    }

    // ---------------------------------------------------------------- crafting

    private static Predicate<ItemStack> is(net.minecraft.tags.TagKey<Item> tag) { return s -> s.is(tag); }

    /** Asks the server to lay out a recipe from the recipe book, waits for the result, then takes it. */
    private void craft(boolean atTable, Predicate<ItemStack> want) {
        then(new Step() {
            int before = -1, asked = -1, takenAt = -1;
            @Override public boolean run(int t) {
                AbstractContainerMenu menu = mc.player.containerMenu;
                if (t > 200 || atTable != (menu instanceof CraftingMenu) || (!atTable && menu != mc.player.inventoryMenu)) return giveUp();
                AbstractCraftingMenu grid = (AbstractCraftingMenu) menu;
                if (before < 0) before = countItems(want);
                if (takenAt >= 0) {
                    // Finished once the server has settled on the new item count.
                    if (t - takenAt > 5 && countItems(want) > before && !grid.getResultSlot().hasItem()) return true;
                    if (t - takenAt < 20 || !grid.getResultSlot().hasItem()) return false;
                    takenAt = -1;
                }
                if (want.test(grid.getResultSlot().getItem())) {
                    press(menu, grid.getResultSlot().index, 0, ContainerInput.QUICK_MOVE);
                    takenAt = t;
                } else if (asked < 0 || t - asked >= 40) {
                    RecipeDisplayEntry recipe = recipe(want);
                    if (recipe == null) return t > 40 && giveUp(); // newly learned recipes can arrive a moment late
                    mc.gameMode.handlePlaceRecipe(menu.containerId, recipe.id(), false);
                    asked = t;
                }
                return false;
            }
            private boolean giveUp() {
                LOG.info("couldn't craft; tools: picks={} shovels={} stone={} logs={} planks={} sticks={}", picks(), shovels(), stone(), logs(), planks(), sticks());
                clearGrid();
                abandon();
                settings().allowInventory.value = true;
                if (++craftFails >= 5) stop("I couldn't craft tools here. Give me a pickaxe and shovel, then /flatten start.");
                return false;
            }
        });
    }

    /** A recipe for this item that we know and have the ingredients for. */
    private RecipeDisplayEntry recipe(Predicate<ItemStack> want) {
        StackedItemContents have = new StackedItemContents();
        mc.player.getInventory().fillStackedContents(have);
        var context = SlotDisplayContext.fromLevel(level);
        for (var group : mc.player.getRecipeBook().getCollections())
            for (RecipeDisplayEntry r : group.getRecipes())
                if (r.canCraft(have) && r.resultItems(context).stream().anyMatch(want)) return r;
        return null;
    }

    private void clearGrid() {
        if (mc.player.containerMenu instanceof AbstractCraftingMenu grid)
            for (Slot s : grid.getInputGridSlots()) if (s.hasItem()) press(grid, s.index, 0, ContainerInput.QUICK_MOVE);
    }

    private int findSlot(AbstractContainerMenu menu, Predicate<ItemStack> want) {
        for (Slot s : menu.slots)
            if (s.container instanceof Inventory && s.getContainerSlot() < 36 && s.hasItem() && want.test(s.getItem())) return s.index;
        return -1;
    }

    private void press(AbstractContainerMenu menu, int slot, int button, ContainerInput kind) {
        mc.gameMode.handleContainerInput(menu.containerId, slot, button, kind, mc.player);
    }

    // ---------------------------------------------------------------- wood

    private final Map<BlockPos, Integer> noWood = new HashMap<>(); // chests without wood, and when we looked
    private int noWoodUntil;

    /** Finds wood until we have the given number of planks: picked chests, then trees, then other chests. False when there is none. */
    private boolean getWood(int need, String what, boolean essential) {
        noWood.values().removeIf(t -> ticks - t > 20 * 300);
        if (woodFromChest(need, what, false)) return true;
        Set<BlockPos> tree = findTree();
        if (tree != null) {
            explain("Chopping the tree at " + tree.iterator().next().toShortString() + ": I need wood for " + what + (chests.isEmpty() ? "." : " and your chests have none."));
            doing = "chopping a tree";
            harvest(tree, s -> s.is(ItemTags.LOGS));
            return true;
        }
        return essential && !rules.only() && woodFromChest(need, what, true);
    }

    private boolean woodFromChest(int need, String what, boolean others) {
        if (freeSlots() == 0) return false;
        BlockPos me = mc.player.blockPosition();
        Predicate<BlockPos> open = c -> !noWood.containsKey(c) && !rules.isBlocked(mc.level, c) && !badChests.contains(c)
            && mc.level.hasChunk(c.getX() >> 4, c.getZ() >> 4) && isStorage(level.getBlockState(c));
        BlockPos chest = (others ? chestsNearby(me) : chests).stream().filter(open).min(Comparator.comparingDouble(c -> c.distSqr(me))).orElse(null);
        if (chest == null) return false;
        noWood.put(chest, ticks);
        baritone().getPathingBehavior().cancelEverything();
        doing = "getting wood from a chest";
        explain("Looking in the chest at " + chest.toShortString() + " for wood: I need it for " + what + ".");
        if (others) hands(false);
        visit(chest);
        then(t -> {
            AbstractContainerMenu menu = mc.player.containerMenu;
            if (menu == mc.player.inventoryMenu) { hands(true); return true; }
            if (t % 4 != 3) return false;
            if (planks() + 4 * logs() < need && freeSlots() > 0 && t < 200) for (var tag : List.of(ItemTags.LOGS, ItemTags.PLANKS)) for (Slot x : menu.slots)
                if (!(x.container instanceof Inventory) && x.hasItem() && x.getItem().is(tag)) {
                    noWood.remove(chest); // it may have more for next time
                    press(menu, x.index, 0, ContainerInput.QUICK_MOVE);
                    return false;
                }
            mc.player.closeContainer();
            hands(true);
            return true;
        });
        return true;
    }

    private List<BlockPos> chestsNearby(BlockPos me) {
        List<BlockPos> found = new ArrayList<>();
        for (int cx = (me.getX() - 32) >> 4; cx <= (me.getX() + 32) >> 4; cx++) for (int cz = (me.getZ() - 32) >> 4; cz <= (me.getZ() + 32) >> 4; cz++)
            if (mc.level.hasChunk(cx, cz)) for (BlockPos c : mc.level.getChunk(cx, cz).getBlockEntities().keySet())
                if (Math.abs(c.getY() - me.getY()) < 16) found.add(c.immutable());
        return found;
    }

    /** No wood for tools. With a pickaxe we can still go on, just slower. */
    private void noWoodForTools() {
        String why = "I need wood for tools, but your chests have none and " + switch (Options.trees) {
            case ANYWHERE -> "I see no trees nearby.";
            case AREA -> rules.gather(mc.level) == null ? "you haven't marked a gathering area yet." : "I see no trees in the gathering area.";
            case NEVER -> "chopping trees is turned off.";
        };
        if (picks() == 0) { stop(why + " Put about 10 logs in a picked chest or your inventory, then /flatten start."); return; }
        if (noWoodUntil == 0) say(why + " I'll carry on with the tools I have.");
        noWoodUntil = ticks + 20 * 60;
    }

    // ---- gathering area
    private boolean marking;
    private BlockPos gatherFirst;

    void markGather() {
        if (running || resume) { say("Stop me first with /flatten stop."); return; }
        clearPreview();
        marking = true;
        gatherFirst = null;
        say("Right-click two opposite corners of the place where I may chop trees, with the " + Options.itemName() + ". Sneak + right-click cancels.");
    }

    void clearGather() {
        marking = false;
        rules.setGather(mc.level, null, null);
        say("Gathering area removed." + (Options.trees == Options.Trees.AREA ? " \"Chop trees\" is still set to the gathering area, so I won't chop any until you mark a new one." : ""));
    }

    private void gatherClick(BlockPos p) {
        if (gatherFirst == null) { gatherFirst = p; say("First corner of the gathering area set. Now the opposite one."); return; }
        if (Math.abs(gatherFirst.getX() - p.getX()) >= 128 || Math.abs(gatherFirst.getZ() - p.getZ()) >= 128) { say("That's too big, 128 blocks a side is the most. Click the second corner again."); return; }
        marking = false;
        rules.setGather(mc.level, gatherFirst, p);
        Options.trees = Options.Trees.AREA;
        Options.save();
        say("Gathering area set (green while you hold the " + Options.itemName() + "). I'll only chop trees there. Change that with \"Chop trees\" in /flatten settings.");
    }

    /** Green box around the gathering area, while the player holds the selection item. */
    private void drawGather() {
        if (running || !mc.player.getMainHandItem().is(Options.item)) return;
        BlockPos[] box = marking && gatherFirst != null ? new BlockPos[] {gatherFirst, gatherFirst} : rules.gather(mc.level);
        if (box != null) net.minecraft.gizmos.Gizmos.cuboid(new net.minecraft.world.phys.AABB(box[0].getX(), box[0].getY(), box[0].getZ(), box[1].getX() + 1, box[1].getY() + 4, box[1].getZ() + 1),
            net.minecraft.gizmos.GizmoStyle.strokeAndFill(0xC030E040, 2f, 0x1830E040));
    }

    private String lastExplained = "";

    /** What we are about to do and why, if the player wants to know. */
    private void explain(String text) {
        if (!Options.explain || text.equals(lastExplained)) return;
        lastExplained = text;
        say("> " + text);
    }

    /** Nearest natural tree. Logs without wild leaves on them (houses!) are ignored. */
    /** The lowest log of everything that could be a tree, between two corners (any height). */
    private void logsIn(BlockPos a, BlockPos b, List<BlockPos> found) {
        for (int x = a.getX(); x <= b.getX(); x++) for (int z = a.getZ(); z <= b.getZ(); z++) {
            if (!mc.level.hasChunk(x >> 4, z >> 4)) continue;
            int h = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
            for (int y = h; y > h - 14; y--) {
                BlockPos q = new BlockPos(x, y, z);
                if (level.getBlockState(q).is(BlockTags.LOGS) && !level.getBlockState(q.below()).is(BlockTags.LOGS)) found.add(q);
            }
        }
    }

    private Set<BlockPos> findTree() {
        BlockPos p = mc.player.blockPosition();
        List<BlockPos> found = new ArrayList<>();
        // Trees in the dig area have to go anyway, so those come first.
        logsIn(min, max, found);
        found.removeIf(q -> q.getY() < min.getY());
        found.sort(Comparator.comparingDouble(q -> q.distSqr(p)));
        List<BlockPos> more = new ArrayList<>();
        BlockPos[] area = Options.trees == Options.Trees.AREA ? rules.gather(mc.level) : null;
        if (area != null) logsIn(area[0], area[1], more);
        if (Options.trees == Options.Trees.ANYWHERE) logsIn(p.offset(-WOOD_RANGE, 0, -WOOD_RANGE), p.offset(WOOD_RANGE, 0, WOOD_RANGE), more);
        more.sort(Comparator.comparingDouble(q -> q.distSqr(p)));
        found.addAll(more);
        for (BlockPos base : found) {
            if (badTrees.contains(base)) continue;
            Set<BlockPos> logs = new LinkedHashSet<>();
            ArrayDeque<BlockPos> open = new ArrayDeque<>(List.of(base));
            int leaves = 0;
            boolean built = false;
            while (!open.isEmpty() && logs.size() < 60) {
                BlockPos q = open.poll();
                if (!logs.add(q)) continue;
                for (BlockPos n : BlockPos.betweenClosed(q.offset(-1, -1, -1), q.offset(1, 1, 1))) {
                    BlockState s = level.getBlockState(n);
                    if (s.is(BlockTags.LOGS) && !logs.contains(n)) open.add(n.immutable());
                    if (s.is(BlockTags.LEAVES) && s.hasProperty(LeavesBlock.PERSISTENT) && !s.getValue(LeavesBlock.PERSISTENT)) leaves++;
                    if (s.is(BlockTags.PLANKS) || s.is(BlockTags.DOORS) || s.is(BlockTags.STAIRS) || s.is(BlockTags.SLABS)
                        || s.is(BlockTags.FENCES) || s.is(BlockTags.IMPERMEABLE) || s.hasBlockEntity()) built = true;
                }
            }
            // Small trees only: 60 logs means a jungle giant or a wall.
            if (!built && leaves >= 5 && logs.size() >= 3 && logs.size() < 60) {
                Set<BlockPos> low = new LinkedHashSet<>();
                for (BlockPos q : logs) if (q.getY() < base.getY() + 7) low.add(q);
                return low;
            }
        }
        return null;
    }

    /** Break exactly these blocks, then pick up the drops. */
    private void harvest(Set<BlockPos> blocks, Predicate<ItemStack> drops) {
        BlockPos lo = blocks.iterator().next(), hi = lo;
        for (BlockPos q : blocks) { lo = BlockPos.min(lo, q); hi = BlockPos.max(hi, q); }
        BlockPos a = lo, b = hi;
        ISchematic shape = Area.only(blocks, a, b);
        then(new Step() {
            int remaining = blocks.size() + 1, since;
            final int travel = 600 + 6 * (int) Math.sqrt(a.distSqr(mc.player.blockPosition())); // a gathering area can be far off
            @Override public boolean run(int t) {
                var builder = baritone().getBuilderProcess();
                if (t == 0) {
                    set(settings().buildInLayers, false);
                    builder.build("harvest", shape, a);
                    return false;
                }
                int now = 0;
                for (BlockPos q : blocks) if (!level.getBlockState(q).isAir()) now++;
                if (now < remaining) { remaining = now; since = t; }
                // Stop when done, stuck, or left with logs too high to reach.
                if (now > 0 && t - since < (remaining == blocks.size() ? travel : 160) && t < 20 * 90 + travel && builder.isActive() && !builder.isPaused()) return false;
                if (now == blocks.size()) badTrees.addAll(blocks);
                baritone().getPathingBehavior().cancelEverything();
                return true;
            }
        });
        then(t -> {
            boolean lying = false;
            for (var e : mc.level.entitiesForRendering())
                if (e instanceof ItemEntity i && drops.test(i.getItem()) && i.blockPosition().distSqr(a) < 200) lying = true;
            if (t < 10) return false; // drops take a moment to appear
            if (!lying || t > 20 * 20) { baritone().getPathingBehavior().cancelEverything(); return true; }
            if (!baritone().getFollowProcess().isActive()) fetch(i -> drops.test(i.getItem()) && i.blockPosition().distSqr(a) < 200);
            return false;
        });
    }

    // ---------------------------------------------------------------- storage

    /** Only what the dig produced: never the player's own items, tools or food. A little stone, dirt and wood is kept while working. */
    private boolean[] storable() {
        boolean[] out = new boolean[36];
        Map<Item, Integer> kept = new HashMap<>();
        int stone = 0, dirt = 0, wood = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getItem(i);
            if (s.isEmpty() || s.isDamageableItem() || s.has(DataComponents.FOOD) || s.is(Items.CRAFTING_TABLE)
                || s.is(Items.CHEST) || s.is(Items.STICK) || s.is(ItemTags.PLANKS)) continue;
            int mine = own.getOrDefault(s.getItem(), 0);
            if (kept.getOrDefault(s.getItem(), 0) < mine) { kept.merge(s.getItem(), s.getCount(), Integer::sum); continue; }
            if (!finishing) {
                if (s.is(Items.COBBLESTONE) && stone < 64) { stone += s.getCount(); continue; }
                if (s.is(Items.DIRT) && dirt < 64) { dirt += s.getCount(); continue; }
                if (s.is(ItemTags.LOGS) && wood < 64) { wood += s.getCount(); continue; }
            }
            out[i] = true;
        }
        return out;
    }

    /** Walks to a chest and opens it. */
    private void visit(BlockPos chest) {
        int[] attempt = {0, 0}; // how many, and when the last one began
        then(t -> {
            var walk = baritone().getCustomGoalProcess();
            if (t == 1) walk.setGoalAndPath(new GoalNear(chest, 2));
            if (t < 20 * 90 && (t - attempt[1] < 5 || walk.isActive())) return false;
            if (mc.player.blockPosition().distSqr(chest) <= 16) return true;
            if (t < 20 * 90 && attempt[0] < 3) { // one failed path doesn't mean there is no way
                if (t - attempt[1] < 40) return false;
                attempt[0]++;
                attempt[1] = t;
                walk.setGoalAndPath(new GoalNear(chest, 2));
                return false;
            }
            say("I can't get to one of the chests, skipping it.");
            badChests.add(chest);
            abandon();
            return false;
        });
        then(t -> {
            if (mc.player.containerMenu != mc.player.inventoryMenu) return t > 5;
            if (t > 60) { say("One of the chests won't open, skipping it."); badChests.add(chest); abandon(); return false; }
            if (t % 20 == 0) click(chest);
            return false;
        });
    }

    // ---- supplies: picked chests first, any other chest nearby only when something essential is missing
    private final Map<BlockPos, Integer> checked = new HashMap<>();
    private boolean ironTried, warnedFood;

    private boolean good(ItemStack s) { return s.has(DataComponents.FOOD) && !BAD_FOOD.contains(s.getItem()); }
    private boolean own(Predicate<ItemStack> p) { return countItems(p) > 0; }
    private static net.minecraft.world.entity.EquipmentSlot armorSlot(ItemStack s) {
        var e = s.get(DataComponents.EQUIPPABLE);
        return e != null && e.slot().getType() == net.minecraft.world.entity.EquipmentSlot.Type.HUMANOID_ARMOR ? e.slot() : null;
    }
    private boolean hasShield() { return mc.player.getOffhandItem().is(Items.SHIELD) || own(s -> s.is(Items.SHIELD)); }

    private boolean lacks(ItemStack s) {
        if (good(s)) return countItems(this::good) < 16;
        if (s.is(Items.SHIELD)) return !hasShield();
        if (s.is(Items.IRON_INGOT)) return !hasShield() && !own(x -> x.is(Items.IRON_INGOT));
        for (var tag : List.of(ItemTags.PICKAXES, ItemTags.SHOVELS, ItemTags.SWORDS))
            if (s.is(tag)) return usable(s) && (cheap(s) ? !own(x -> x.is(tag) && usable(x)) : !own(x -> x.is(tag) && usable(x) && !cheap(x)));
        var slot = armorSlot(s);
        return slot != null && mc.player.getItemBySlot(slot).isEmpty() && !own(x -> armorSlot(x) == slot);
    }

    private boolean supply() {
        boolean noFood = !own(this::good), essential = noFood || picks() == 0 || shovels() == 0;
        boolean wants = essential || countItems(this::good) < 8 || !hasShield() || swords() == 0;
        for (var slot : List.of(net.minecraft.world.entity.EquipmentSlot.HEAD, net.minecraft.world.entity.EquipmentSlot.CHEST,
            net.minecraft.world.entity.EquipmentSlot.LEGS, net.minecraft.world.entity.EquipmentSlot.FEET)) wants |= mc.player.getItemBySlot(slot).isEmpty();
        if (!wants || freeSlots() == 0) return false;
        checked.values().removeIf(t -> ticks - t > 20 * 300);
        BlockPos me = mc.player.blockPosition();
        Comparator<BlockPos> nearest = Comparator.comparingDouble(c -> c.distSqr(me));
        Predicate<BlockPos> open = c -> !checked.containsKey(c) && !rules.isBlocked(mc.level, c) && !badChests.contains(c) && mc.level.hasChunk(c.getX() >> 4, c.getZ() >> 4) && isStorage(level.getBlockState(c));
        BlockPos chest = chests.stream().filter(open).min(nearest).orElse(null);
        boolean other = chest == null;
        if (other && essential && !rules.only()) {
            chest = chestsNearby(me).stream().filter(open).min(nearest).orElse(null);
        }
        if (chest == null) return false;
        checked.put(chest, ticks);
        baritone().getPathingBehavior().cancelEverything();
        doing = "checking a chest for supplies";
        explain("Looking in the chest at " + chest.toShortString() + ": I'm short of " + (noFood ? "food" : picks() == 0 || shovels() == 0 ? "tools" : "food, armor or gear") + ".");
        if (other) hands(false); // never dig through somebody's wall to reach a chest
        visit(chest);
        then(t -> {
            AbstractContainerMenu menu = mc.player.containerMenu;
            if (menu == mc.player.inventoryMenu) { hands(true); return true; }
            if (t % 4 != 3) return false;
            if (freeSlots() > 0 && t < 200) for (Slot x : menu.slots)
                if (!(x.container instanceof Inventory) && x.hasItem() && lacks(x.getItem())) { press(menu, x.index, 0, ContainerInput.QUICK_MOVE); return false; }
            mc.player.closeContainer();
            hands(true);
            return true;
        });
        return true;
    }

    private void hands(boolean free) { settings().allowBreak.value = settings().allowPlace.value = free; }

    private void wearArmor() {
        if (mc.player.containerMenu != mc.player.inventoryMenu) return;
        int i = findSlot(mc.player.inventoryMenu, s -> armorSlot(s) != null && mc.player.getItemBySlot(armorSlot(s)).isEmpty());
        if (i >= 0) press(mc.player.inventoryMenu, i, 0, ContainerInput.QUICK_MOVE);
    }

    /** One try per start: a shield first, then an iron pickaxe, from ingots and wood already at hand. */
    private boolean craftIron() {
        int iron = countItems(s -> s.is(Items.IRON_INGOT));
        boolean shield = !hasShield() && iron >= 1;
        boolean pick = iron - (shield ? 1 : 0) >= 3 && !own(s -> s.is(ItemTags.PICKAXES) && usable(s) && !cheap(s));
        if (ironTried || (!shield && !pick)) return false;
        boolean table = own(s -> s.is(Items.CRAFTING_TABLE)) || nearbyTable() != null;
        int need = (shield ? 6 : 0) + (pick && sticks() < 2 ? 2 : 0) + (table ? 0 : 4);
        if (planks() + 4 * logs() < need) {
            if (getWood(need, shield ? "a shield" : "an iron pickaxe", false)) return true;
            ironTried = true;
            return false;
        }
        ironTried = true;
        explain("Making " + (shield ? "a shield" : "an iron pickaxe") + ": I have the iron for it.");
        baritone().getPathingBehavior().cancelEverything();
        doing = "crafting iron gear";
        settings().allowInventory.value = false;
        for (int n = planks(); n < need; n += 4) craft(false, is(ItemTags.PLANKS));
        if (pick && sticks() < 2) craft(false, s -> s.is(Items.STICK));
        if (!table) craft(false, s -> s.is(Items.CRAFTING_TABLE));
        BlockPos[] at = openTable();
        if (shield) craft(true, s -> s.is(Items.SHIELD));
        if (pick) craft(true, s -> s.is(Items.IRON_PICKAXE));
        leaveTable(at);
        return true;
    }

    /** After a hunt: pick the meat up. */
    private void collectFood() {
        doing = "picking up food";
        then(t -> {
            boolean lying = false;
            for (var e : mc.level.entitiesForRendering())
                if (e instanceof ItemEntity i && i.getItem().has(DataComponents.FOOD) && i.distanceTo(mc.player) < 12) lying = true;
            if (t < 30) return false;
            if (!lying || t > 300) { baritone().getPathingBehavior().cancelEverything(); return true; }
            if (!baritone().getFollowProcess().isActive()) {
                BlockPos here = mc.player.blockPosition();
                fetch(i -> i.getItem().has(DataComponents.FOOD) && i.blockPosition().distSqr(here) < 200);
            }
            return false;
        });
    }

    /** At the end: a slot where collected items got mixed into the player's own stack, or -1. */
    private int mixedSlot() {
        if (!finishing) return -1;
        Map<Item, Integer> now = itemCounts();
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getItem(i);
            int extra = s.isEmpty() ? 0 : now.get(s.getItem()) - own.getOrDefault(s.getItem(), 0);
            if (extra > 0 && extra < s.getCount() && s.getItem() instanceof BlockItem && !s.is(Items.CRAFTING_TABLE)
                && !s.is(Items.CHEST) && !s.is(ItemTags.PLANKS)) return i;
        }
        return -1;
    }

    private boolean store() {
        boolean any = mixedSlot() >= 0;
        for (boolean b : storable()) any |= b;
        if (!any) return false;
        checkChests();
        BlockPos chest = chests.stream().filter(c -> !fullChests.contains(c) && !badChests.contains(c))
            .min(Comparator.comparingDouble(c -> c.distSqr(mc.player.blockPosition()))).orElse(null);
        if (chest == null) return makeChest();
        doing = "storing blocks";
        explain("Putting blocks in the chest at " + chest.toShortString() + (finishing ? ": the digging is done." : ": my inventory is nearly full."));
        baritone().getPathingBehavior().cancelEverything();
        visit(chest);
        then(new Step() {
            List<Integer> order;
            int next, from = -1, to = -1, singles;
            /** Picks the mixed stack up, puts the collected part in the chest one by one, and puts the player's part back. */
            private boolean split(AbstractContainerMenu menu) {
                if (from >= 0) {
                    if (singles-- > 0) { press(menu, to, 1, ContainerInput.PICKUP); return true; }
                    press(menu, from, 0, ContainerInput.PICKUP);
                    from = -1;
                    return true;
                }
                int slot = mixedSlot();
                if (slot < 0 || !menu.getCarried().isEmpty()) return false;
                ItemStack stack = mc.player.getInventory().getItem(slot);
                int extra = countItems(s -> s.is(stack.getItem())) - own.getOrDefault(stack.getItem(), 0);
                to = -1;
                for (Slot s : menu.slots) {
                    if (s.container instanceof Inventory) { if (s.getContainerSlot() == slot) from = s.index; continue; }
                    if (to < 0 && (!s.hasItem() || (ItemStack.isSameItemSameComponents(s.getItem(), stack)
                        && s.getItem().getCount() + extra <= stack.getMaxStackSize()))) to = s.index;
                }
                if (from < 0 || to < 0) { from = -1; return false; }
                singles = extra;
                press(menu, from, 0, ContainerInput.PICKUP);
                return true;
            }
            @Override public boolean run(int t) {
                AbstractContainerMenu menu = mc.player.containerMenu;
                if (menu == mc.player.inventoryMenu) return true;
                if (t % 2 != 0) return false;
                boolean[] move = storable();
                if (order == null) {
                    order = new ArrayList<>();
                    for (int n = 0; n < 36; n++) order.add(n);
                    order.sort(Comparator.comparing(n -> mc.player.getInventory().getItem(n).getItem().toString())); // same things side by side
                }
                while (next < 36 && !move[order.get(next)]) next++;
                if (next < 36) {
                    for (Slot s : menu.slots)
                        if (s.container instanceof Inventory && s.getContainerSlot() == order.get(next)) { press(menu, s.index, 0, ContainerInput.QUICK_MOVE); break; }
                    next++;
                    return false;
                }
                for (boolean b : move) if (b) fullChests.add(chest);
                if (split(menu)) return false;
                if (mixedSlot() >= 0) fullChests.add(chest);
                mc.player.closeContainer();
                return true;
            }
        });
        return true;
    }

    /** Gets wood if needed, crafts a chest and puts it beside the full one, or beside the area if there is none yet. */
    private boolean makeChest() {
        if (warnedFull) return false;
        boolean have = countItems(s -> s.is(Items.CHEST)) > 0;
        boolean table = countItems(s -> s.is(Items.CRAFTING_TABLE)) > 0 || nearbyTable() != null;
        int needPlanks = have ? 0 : table ? 8 : 12;
        boolean needWood = planks() + 4 * logs() < needPlanks;
        BlockPos spot = chestSpot();
        if (needWood && spot != null && chestTries < 6 && getWood(needPlanks, "a chest", true)) { chestTries++; return true; }
        if (chestTries++ >= 6 || spot == null || needWood) {
            warnedFull = true;
            say((spot == null ? "I see no good place for another chest." : needWood ? "I need wood for a chest and can't get any nearby." : "I couldn't make a chest here.")
                + (finishing ? " The last blocks are in your inventory." : " I'll keep digging, but extra blocks stay on the ground. Pick another chest with the " + Options.itemName() + " after /flatten stop."));
            return false;
        }
        baritone().getPathingBehavior().cancelEverything();
        doing = "making a chest";
        explain("Making a chest: " + (chests.isEmpty() ? "you haven't picked one." : "the others are full."));
        if (!have) {
            settings().allowInventory.value = false;
            for (int n = planks(); n < needPlanks; n += 4) craft(false, is(ItemTags.PLANKS));
            if (!table) craft(false, s -> s.is(Items.CRAFTING_TABLE));
            BlockPos[] at = openTable();
            craft(true, s -> s.is(Items.CHEST));
            leaveTable(at);
        }
        then(t -> {
            var goal = baritone().getCustomGoalProcess();
            if (t == 1) goal.setGoalAndPath(new Beside(spot));
            if (t < 5 || (goal.isActive() && t < 20 * 90)) return false;
            if (new Beside(spot).isInGoal(mc.player.blockPosition())) return true;
            badChests.add(spot); // can't get there, so try somewhere else next time
            abandon();
            return false;
        });
        then(t -> {
            if (level.getBlockState(spot).is(Blocks.CHEST)) {
                if (t % 20 != 10) return false; // give the server a moment to disagree
                chests.add(spot);
                rules.savePicked(level, chests);
                chestTries = 0;
                say("Made a chest at " + spot.toShortString() + ".");
                return true;
            }
            if (t > 100) { badChests.add(spot); abandon(); return false; }
            if (t % 20 == 0 && hold(s -> s.is(Items.CHEST))) click(spot.below());
            return false;
        });
        return true;
    }

    /** Within reach of the block, but not standing in it. */
    private record Beside(BlockPos p) implements Goal {
        @Override public boolean isInGoal(int x, int y, int z) {
            return p.distSqr(new BlockPos(x, y, z)) <= 9 && !(x == p.getX() && z == p.getZ());
        }
        @Override public double heuristic(int x, int y, int z) { return new GoalNear(p, 2).heuristic(x, y, z); }
    }

    private BlockPos chestSpot() {
        BlockPos me = mc.player.blockPosition();
        Comparator<BlockPos> nearest = Comparator.comparingDouble(q -> q.distSqr(me));
        List<BlockPos> spots = new ArrayList<>();
        for (BlockPos c : chests) if (!badChests.contains(c))
            for (Direction d : Direction.Plane.HORIZONTAL) if (chestFits(c.relative(d))) spots.add(c.relative(d));
        if (spots.isEmpty()) // boxed in: go on top of one instead
            for (BlockPos c : chests) if (!badChests.contains(c) && level.getBlockState(c).is(Blocks.CHEST) && chestFits(c.above())) spots.add(c.above());
        if (spots.isEmpty())
            for (int x = min.getX() - 6; x <= max.getX() + 6; x++) for (int z = min.getZ() - 6; z <= max.getZ() + 6; z++) {
                boolean close = x >= min.getX() - 1 && x <= max.getX() + 1 && z >= min.getZ() - 1 && z <= max.getZ() + 1;
                if (close || !mc.level.hasChunk(x >> 4, z >> 4)) continue;
                BlockPos q = new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z), z);
                if (chestFits(q)) spots.add(q);
            }
        return spots.stream().min(nearest).orElse(null);
    }

    private boolean chestFits(BlockPos q) {
        boolean inArea = q.getX() >= min.getX() && q.getX() <= max.getX() && q.getZ() >= min.getZ() && q.getZ() <= max.getZ() && q.getY() >= min.getY() - 1;
        BlockState under = level.getBlockState(q.below());
        boolean stand = under.is(Blocks.CHEST) || (under.isCollisionShapeFullBlock(level, q.below()) && !under.is(BlockTags.LEAVES) && !under.hasBlockEntity());
        if (inArea || badChests.contains(q) || !stand || !level.getBlockState(q).canBeReplaced() || !level.getFluidState(q).isEmpty()
            || level.getBlockState(q.above()).isSolidRender()) return false;
        // Never join up with a chest that wasn't picked for this.
        for (Direction d : Direction.Plane.HORIZONTAL)
            if (level.getBlockState(q.relative(d)).getBlock() instanceof ChestBlock && !chests.contains(q.relative(d))) return false;
        return true;
    }

    // ---------------------------------------------------------------- food

    private boolean eat() {
        int food = mc.player.getFoodData().getFoodLevel();
        if (!eating) {
            boolean want = mc.player.onGround() && (guard.healing() ? food < 20 : (food <= 14 || (food < 18 && mc.player.getHealth() < 16)) && steps.isEmpty()); // 18 food or more is what heals
            if (!want || !hold(this::edible)) return false;
            eating = true;
            doing = "eating";
            explain("Eating.");
            if (!guard.healing()) baritone().getPathingBehavior().cancelEverything(); // the guard already holds Baritone still
        }
        if (food >= (guard.healing() ? 20 : 18) || !edible(mc.player.getInventory().getSelectedItem())) {
            eating = false;
            mc.options.keyUse.setDown(false);
            return false;
        }
        mc.player.setXRot(-80); // look up, so we don't open or place something instead
        mc.options.keyUse.setDown(true);
        return true;
    }

    /** Rotten flesh and raw chicken only when there is nothing better. */
    private boolean edible(ItemStack s) {
        return good(s) || ((s.is(Items.ROTTEN_FLESH) || s.is(Items.CHICKEN)) && !own(this::good));
    }

    // ---------------------------------------------------------------- inventory helpers

    private int countItems(Predicate<ItemStack> want) {
        int n = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getItem(i);
            if (!s.isEmpty() && want.test(s)) n += s.getCount();
        }
        return n;
    }

    private int freeSlots() {
        int n = 0;
        for (int i = 0; i < 36; i++) if (mc.player.getInventory().getItem(i).isEmpty()) n++;
        return n;
    }

    /** Puts a matching item in the hand, swapping it out of the backpack if needed. */
    private boolean hold(Predicate<ItemStack> want) {
        Inventory inv = mc.player.getInventory();
        for (int i = 0; i < 9; i++) if (!inv.getItem(i).isEmpty() && want.test(inv.getItem(i))) { inv.setSelectedSlot(i); return true; }
        if (mc.player.containerMenu != mc.player.inventoryMenu) return false;
        int from = findSlot(mc.player.inventoryMenu, want);
        if (from < 0) return false;
        press(mc.player.inventoryMenu, from, 6, ContainerInput.SWAP);
        inv.setSelectedSlot(6);
        return true;
    }

    // ---------------------------------------------------------------- Baritone

    private static IBaritone baritone() { return BaritoneAPI.getProvider().getPrimaryBaritone(); }
    private static Settings settings() { return BaritoneAPI.getSettings(); }

    private <T> void set(Settings.Setting<T> s, T value) {
        savedSettings.putIfAbsent(s, s.value);
        s.value = value;
    }

    private void applySettings() {
        Settings s = settings();
        set(s.allowInventory, true);
        set(s.useSwordToMine, false);
        set(s.allowBreak, true);
        set(s.allowPlace, true);
        set(s.followRadius, 0);
        set(s.followOffsetDistance, 0d);
        set(s.followTargetMaxDistance, 0);
        set(s.itemSaver, true);
        set(s.itemSaverThreshold, WORN_OUT);
        set(s.layerOrder, true);
        set(s.layerHeight, 3);
        set(s.breakFromAbove, true);
        set(s.randomLooking, 0d); // aim wobble makes it lose the block it is breaking
        set(s.randomLooking113, 0d);
        set(s.goalBreakFromAbove, true);
        set(s.notificationOnBuildFinished, false);
        List<Block> keep = new ArrayList<>(s.blocksToDisallowBreaking.value);
        for (Block b : net.minecraft.core.registries.BuiltInRegistries.BLOCK) {
            BlockState st = b.defaultBlockState();
            if ((st.hasBlockEntity() || st.is(BlockTags.BEDS)) && !keep.contains(b)) keep.add(b);
        }
        set(s.blocksToDisallowBreaking, keep);
    }

    @SuppressWarnings("unchecked")
    private void restoreSettings() {
        savedSettings.forEach((s, v) -> ((Settings.Setting<Object>) s).value = v);
        savedSettings.clear();
    }

    private void say(String text) {
        if (mc.player != null) mc.player.sendSystemMessage(Component.literal("[Flattener] " + text));
    }
}
