package flattener;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

/** What the player can change on the settings screen. Kept in config/flattener.properties. */
public final class Options {
    public enum Color {
        RED(0xFF2020), ORANGE(0xFF8C1A), YELLOW(0xFFE61A), GREEN(0x30E040), BLUE(0x3070FF), PURPLE(0xA040FF), WHITE(0xFFFFFF);
        final int rgb;
        Color(int rgb) { this.rgb = rgb; }
        String label() { return name().charAt(0) + name().substring(1).toLowerCase(java.util.Locale.ROOT); }
    }

    public enum Trees {
        ANYWHERE("anywhere"), AREA("gather area"), NEVER("never");
        final String label;
        Trees(String label) { this.label = label; }
    }

    static final List<Integer> COMEBACKS = List.of(0, 1, 3, 5, 10);
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("flattener.properties");

    public static Item item;
    public static boolean fight, hunt, wholeChunk, preview, explain;
    public static Trees trees;
    public static int comebacks;
    public static Color color;

    static { load(); }

    private Options() {}

    public static void reset() {
        item = Items.WOODEN_HOE;
        fight = hunt = wholeChunk = preview = true;
        comebacks = 3;
        explain = false;
        trees = Trees.ANYWHERE;
        color = Color.RED;
    }

    static String itemName() { return Component.translatable(item.getDescriptionId()).getString().toLowerCase(java.util.Locale.ROOT); }

    /** Anything missing or misspelt in the file just keeps its default. */
    public static void load() {
        reset();
        if (!Files.exists(FILE)) return;
        Properties p = new Properties();
        try (Reader in = Files.newBufferedReader(FILE)) { p.load(in); }
        catch (IOException | IllegalArgumentException e) { Bot.LOG.warn("couldn't read {}", FILE, e); return; }
        Identifier id = Identifier.tryParse(p.getProperty("selection-item", ""));
        if (id != null && BuiltInRegistries.ITEM.containsKey(id) && BuiltInRegistries.ITEM.getValue(id) != Items.AIR) item = BuiltInRegistries.ITEM.getValue(id);
        fight = !"false".equals(p.getProperty("fight-monsters"));
        hunt = !"false".equals(p.getProperty("hunt-animals"));
        wholeChunk = !"false".equals(p.getProperty("pick-up-in-whole-chunk"));
        preview = !"false".equals(p.getProperty("show-preview"));
        explain = "true".equals(p.getProperty("explain-actions"));
        try { trees = Trees.valueOf(p.getProperty("chop-trees", "ANYWHERE")); } catch (IllegalArgumentException e) { }
        try { comebacks = Math.clamp(Integer.parseInt(p.getProperty("come-back-after-dying", "3")), 0, 10); } catch (NumberFormatException e) { }
        try { color = Color.valueOf(p.getProperty("preview-color", "RED")); } catch (IllegalArgumentException e) { }
    }

    public static void save() {
        Properties p = new Properties();
        p.setProperty("selection-item", BuiltInRegistries.ITEM.getKey(item).toString());
        p.setProperty("fight-monsters", "" + fight);
        p.setProperty("hunt-animals", "" + hunt);
        p.setProperty("pick-up-in-whole-chunk", "" + wholeChunk);
        p.setProperty("show-preview", "" + preview);
        p.setProperty("explain-actions", "" + explain);
        p.setProperty("chop-trees", trees.name());
        p.setProperty("come-back-after-dying", "" + comebacks);
        p.setProperty("preview-color", color.name());
        try {
            Files.createDirectories(FILE.getParent());
            try (Writer out = Files.newBufferedWriter(FILE)) { p.store(out, "Flattener settings"); }
        } catch (IOException e) { Bot.LOG.warn("couldn't save {}", FILE, e); }
    }
}
