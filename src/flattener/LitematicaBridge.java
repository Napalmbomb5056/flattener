package flattener;

import baritone.utils.schematic.litematica.LitematicaHelper;
import net.minecraft.core.BlockPos;

/** Kept apart so the mod still loads without Litematica. */
final class LitematicaBridge {
    private LitematicaBridge() {}

    static boolean available() {
        return LitematicaHelper.isLitematicaPresent() && LitematicaHelper.hasLoadedSchematic(0);
    }

    static BlockPos[] footprint() {
        var placed = LitematicaHelper.getSchematic(0);
        BlockPos a = new BlockPos(placed.second().getX(), placed.second().getY(), placed.second().getZ());
        return new BlockPos[] {a, a.offset(placed.first().widthX() - 1, 0, placed.first().lengthZ() - 1)};
    }
}
