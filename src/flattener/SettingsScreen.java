package flattener;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.layouts.GridLayout;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

/** Opened from Mod Menu or with /flatten settings. Changes count right away and are saved on closing. */
public final class SettingsScreen extends Screen {
    private final Screen parent;
    private HeaderAndFooterLayout layout;
    private boolean sure;

    public SettingsScreen(Screen parent) {
        super(Component.literal("Flattener settings"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        layout = new HeaderAndFooterLayout(this);
        layout.addTitleHeader(getTitle(), font);
        GridLayout grid = new GridLayout();
        grid.defaultCellSetting().padding(4, 2);
        GridLayout.RowHelper rows = grid.createRowHelper(2);
        ChestRules rules = FlattenerMod.BOT.rules;

        Item held = minecraft.player == null ? Items.AIR : minecraft.player.getMainHandItem().getItem();
        Button item = Button.builder(text("Selection item: " + Options.itemName() + (held == Items.AIR || held == Options.item ? "" : " - click to use what you're holding")), b -> {
            Options.item = held;
            rebuildWidgets();
        }).width(308).tooltip(text("The item you right-click corners and chests with. To change it, hold another item and open this screen again.")).build();
        item.active = held != Items.AIR && held != Options.item;
        rows.addChild(item, 2);

        rows.addChild(CycleButton.<Boolean>builder(on -> text(on ? "picked only" : "any nearby"), rules.only())
            .withValues(false, true).withTooltip(on -> tip(on ? "Only uses chests you picked, and ones it made itself." : "Uses your picked chests first, and others nearby if it runs out of food or tools. Never blacklisted ones."))
            .create(0, 0, 150, 20, text("Chests"), (b, on) -> rules.setOnly(on)));
        boolean any = minecraft.level != null && rules.anyBlocked(minecraft.level);
        Button clear = Button.builder(text("Clear chest blacklist"), b -> {
            if (!sure) { sure = true; b.setMessage(text("Sure? Click again")); return; }
            rules.clearBlocked(minecraft.level);
            rebuildWidgets();
        }).width(150).tooltip(text(any ? "Takes every chest in this world and dimension off the blacklist." : "No blacklisted chests here.")).build();
        clear.active = any;
        sure = false;
        rows.addChild(clear);

        rows.addChild(onOff("Fight monsters", "When off, it never attacks monsters. It only runs away and blocks, so monsters will often kill it at night.", Options.fight, on -> Options.fight = on));
        rows.addChild(onOff("Hunt for food", "Kills farm animals nearby when it has nothing left to eat. Never babies or animals with a name tag.", Options.hunt, on -> Options.hunt = on));

        List<Integer> times = new ArrayList<>(Options.COMEBACKS);
        if (!times.contains(Options.comebacks)) { times.add(Options.comebacks); times.sort(null); }
        rows.addChild(CycleButton.<Integer>builder(n -> text(n == 0 ? "never" : n == 1 ? "once" : n + " times"), Options.comebacks)
            .withValues(times).withTooltip(n -> tip("How often it walks back, picks up its items and carries on after dying."))
            .create(0, 0, 150, 20, text("Return after dying"), (b, n) -> Options.comebacks = n));
        rows.addChild(CycleButton.<Boolean>builder(on -> text(on ? "whole chunk" : "area only"), Options.wholeChunk)
            .withValues(true, false).withTooltip(on -> tip(on ? "Picks up items anywhere in the chunks your area touches." : "Picks up items only in and right next to your area."))
            .create(0, 0, 150, 20, text("Pick up items"), (b, on) -> Options.wholeChunk = on));

        CycleButton<Options.Color> color = CycleButton.<Options.Color>builder(c -> Component.literal(c.label()).withColor(c.rgb), Options.color)
            .withValues(Options.Color.values()).withTooltip(c -> tip("The color of the blocks that will be removed."))
            .create(0, 0, 150, 20, text("Preview color"), (b, c) -> Options.color = c);
        color.active = Options.preview;
        rows.addChild(onOff("Show preview", "Colors in the blocks that will be removed.", Options.preview, on -> { Options.preview = on; color.active = on; }));
        rows.addChild(color);

        BlockPos[] area = minecraft.level == null ? null : rules.gather(minecraft.level);
        rows.addChild(CycleButton.<Options.Trees>builder(t -> text(t.label), Options.trees)
            .withValues(Options.Trees.values()).withTooltip(t -> tip(switch (t) {
                case ANYWHERE -> "Chops trees nearby when it needs wood and your chests have none.";
                case AREA -> "Only chops trees in your gathering area" + (area == null && minecraft.level != null ? ". You haven't marked one here yet." : ".");
                case NEVER -> "Only uses wood from its inventory and from chests.";
            } + " Trees in the dig area are always removed."))
            .create(0, 0, 150, 20, text("Chop trees"), (b, t) -> Options.trees = t));
        Button gather = Button.builder(text(area == null ? "Mark gathering area" : "Remove gathering area"), b -> {
            if (area == null) { minecraft.gui.setScreen(null); FlattenerMod.BOT.markGather(); }
            else { FlattenerMod.BOT.clearGather(); rebuildWidgets(); }
        }).width(150).tooltip(text("The place where the bot may chop trees. Marked with two right-clicks, like the dig area.")).build();
        gather.active = minecraft.level != null && !FlattenerMod.BOT.isRunning();
        rows.addChild(gather);
        rows.addChild(onOff("Explain actions", "Says in chat what it's about to do, and why.", Options.explain, on -> Options.explain = on), 2, grid.newCellSettings().alignHorizontallyCenter());
        layout.addToContents(grid);

        LinearLayout footer = layout.addToFooter(LinearLayout.horizontal().spacing(8));
        footer.addChild(Button.builder(text("Reset to defaults"), b -> { Options.reset(); rules.setOnly(false); rebuildWidgets(); }).width(150)
            .tooltip(text("Your picked chests and the blacklist stay.")).build());
        footer.addChild(Button.builder(CommonComponents.GUI_DONE, b -> onClose()).width(150).build());
        layout.visitWidgets(this::addRenderableWidget);
        repositionElements();
    }

    private static Component text(String s) { return Component.literal(s); }
    private static Tooltip tip(String s) { return Tooltip.create(text(s)); }

    private static CycleButton<Boolean> onOff(String name, String about, boolean now, java.util.function.Consumer<Boolean> set) {
        return CycleButton.onOffBuilder(now).withTooltip(on -> tip(about)).create(0, 0, 150, 20, text(name), (b, on) -> set.accept(on));
    }

    @Override protected void repositionElements() { layout.arrangeElements(); }
    @Override public void onClose() { minecraft.gui.setScreen(parent); }
    @Override public void removed() { Options.save(); }
}
