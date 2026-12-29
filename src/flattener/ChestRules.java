package flattener;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;

/** The chests the player picked, and the ones to leave alone. Remembered per server and dimension in config/flattener-chests.txt. */
final class ChestRules {
    private static final String ONLY = "only-picked-chests";
    private static final String PICK = "picked: ", GATHER = "gather: ";
    private final Path file = FabricLoader.getInstance().getConfigDir().resolve("flattener-chests.txt");
    private final TreeSet<String> blocked = new TreeSet<>();
    private final TreeSet<String> picked = new TreeSet<>();
    private final java.util.TreeMap<String, String> gather = new java.util.TreeMap<>(); // place -> corners of the gathering area
    private boolean only;

    ChestRules() {
        try {
            if (Files.exists(file)) for (String line : Files.readAllLines(file)) {
                if (line.equals(ONLY)) only = true;
                else if (line.startsWith(PICK)) picked.add(line.substring(PICK.length()));
                else if (line.startsWith(GATHER)) { int cut = line.lastIndexOf("| ") + 2; gather.put(line.substring(GATHER.length(), cut), line.substring(cut)); }
                else if (!line.isBlank()) blocked.add(line);
            }
        } catch (IOException e) { Bot.LOG.warn("couldn't read {}", file, e); }
    }

    boolean only() { return only; }
    boolean setOnly(boolean on) { only = on; return save(); }

    /** Both halves of a double chest count as one chest. */
    static List<BlockPos> halves(Level level, BlockPos p) {
        List<BlockPos> l = new ArrayList<>(List.of(p.immutable()));
        BlockState s = level.getBlockState(p);
        if (s.getBlock() instanceof ChestBlock && s.getValue(ChestBlock.TYPE) != ChestType.SINGLE) l.add(p.relative(ChestBlock.getConnectedDirection(s)).immutable());
        return l;
    }

    boolean isBlocked(Level level, BlockPos p) {
        if (blocked.isEmpty()) return false;
        for (BlockPos q : halves(level, p)) if (blocked.contains(key(level, q))) return true;
        return false;
    }

    /** The two corners of the gathering area in this world and dimension, or null. */
    BlockPos[] gather(Level level) {
        String box = gather.get(place(level));
        if (box == null) return null;
        try {
            int[] n = java.util.Arrays.stream(box.split(" ")).mapToInt(Integer::parseInt).toArray();
            return new BlockPos[] {new BlockPos(n[0], n[1], n[2]), new BlockPos(n[3], n[4], n[5])};
        } catch (RuntimeException e) { return null; }
    }

    void setGather(Level level, BlockPos a, BlockPos b) {
        if (a == null) gather.remove(place(level));
        else {
            BlockPos lo = BlockPos.min(a, b), hi = BlockPos.max(a, b);
            gather.put(place(level), lo.getX() + " " + lo.getY() + " " + lo.getZ() + " " + hi.getX() + " " + hi.getY() + " " + hi.getZ());
        }
        save();
    }

    boolean anyBlocked(Level level) { return blocked.stream().anyMatch(s -> s.startsWith(place(level))); }
    void clearBlocked(Level level) { if (blocked.removeIf(s -> s.startsWith(place(level)))) save(); }

    boolean set(Level level, BlockPos p, boolean block) {
        for (BlockPos q : halves(level, p)) if (block) blocked.add(key(level, q)); else blocked.remove(key(level, q));
        return save();
    }

    /** The storage chests saved for this server and dimension. */
    List<BlockPos> picked(Level level) {
        List<BlockPos> l = new ArrayList<>();
        for (String s : picked) if (s.startsWith(place(level))) try {
            String[] n = s.substring(place(level).length()).split(" ");
            l.add(new BlockPos(Integer.parseInt(n[0]), Integer.parseInt(n[1]), Integer.parseInt(n[2])));
        } catch (RuntimeException e) { Bot.LOG.warn("skipping odd line {}", s); }
        return l;
    }

    void savePicked(Level level, List<BlockPos> chests) {
        TreeSet<String> before = new TreeSet<>(picked);
        picked.removeIf(s -> s.startsWith(place(level)));
        for (BlockPos p : chests) picked.add(key(level, p));
        if (!picked.equals(before)) save();
    }

    private static String place(Level level) {
        Minecraft mc = Minecraft.getInstance();
        String world = mc.getSingleplayerServer() != null ? "world " + mc.getSingleplayerServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).toAbsolutePath().normalize().getFileName()
            : mc.getCurrentServer() != null ? mc.getCurrentServer().ip : "?";
        return world + " | " + level.dimension() + " | ";
    }

    private static String key(Level level, BlockPos p) { return place(level) + p.getX() + " " + p.getY() + " " + p.getZ(); }

    /** False when it couldn't be written, so it only lasts until the game closes. */
    private boolean save() {
        List<String> lines = new ArrayList<>(blocked);
        for (String p : picked) lines.add(PICK + p);
        gather.forEach((place, box) -> lines.add(GATHER + place + box));
        if (only) lines.add(0, ONLY);
        try { Files.createDirectories(file.getParent()); Files.write(file, lines); return true; }
        catch (IOException e) { Bot.LOG.warn("couldn't save {}", file, e); return false; }
    }
}
