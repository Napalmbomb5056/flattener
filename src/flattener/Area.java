package flattener;

import baritone.api.schematic.ISchematic;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** The shapes handed to Baritone's builder. Returning "current" means "leave this block alone". */
final class Area {
    static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final Set<Block> FILL = Set.of(Blocks.DIRT, Blocks.COBBLESTONE, Blocks.STONE, Blocks.ANDESITE,
        Blocks.DIORITE, Blocks.GRANITE, Blocks.COBBLED_DEEPSLATE, Blocks.TUFF, Blocks.COARSE_DIRT);

    private Area() {}

    /** Chests, furnaces, signs, beds, bedrock and flowing liquid are never dug. */
    static boolean keep(Level level, BlockPos pos, BlockState s) {
        return s.hasBlockEntity() || s.is(BlockTags.BEDS) || s.getDestroySpeed(level, pos) < 0
            || (s.getBlock() instanceof net.minecraft.world.level.block.LiquidBlock && !s.getFluidState().isSource());
    }

    static boolean needsDigging(Level level, BlockPos pos) {
        BlockState s = level.getBlockState(pos);
        return !s.isAir() && !keep(level, pos, s);
    }

    /** Tall grass and flowers break by themselves when the block they grow on is dug. */
    static boolean popsOff(Level level, BlockPos pos, BlockState s, int minY) {
        if (!(s.getBlock() instanceof net.minecraft.world.level.block.VegetationBlock)) return false;
        BlockPos q = pos.below();
        while (level.getBlockState(q).getBlock() instanceof net.minecraft.world.level.block.VegetationBlock) q = q.below();
        return q.getY() >= minY && level.getBlockState(q).getFluidState().isEmpty() && needsDigging(level, q);
    }

    /** What counts as work: everything to dig except plants that go on their own. */
    static boolean isWork(Level level, BlockPos pos, int minY) {
        return needsDigging(level, pos) && !popsOff(level, pos, level.getBlockState(pos), minY);
    }

    static boolean needsFilling(Level level, BlockPos pos) {
        return level.getBlockState(pos).canBeReplaced();
    }

    private abstract static class Box implements ISchematic {
        final BlockPos min, max;
        Box(BlockPos min, BlockPos max) { this.min = min; this.max = max; }
        @Override public int widthX() { return max.getX() - min.getX() + 1; }
        @Override public int heightY() { return max.getY() - min.getY() + 1; }
        @Override public int lengthZ() { return max.getZ() - min.getZ() + 1; }
    }

    static boolean fallsOff(BlockState s) {
        return s.hasProperty(net.minecraft.world.level.block.LeavesBlock.PERSISTENT) && !s.getValue(net.minecraft.world.level.block.LeavesBlock.PERSISTENT);
    }

    static ISchematic dig(Level level, BlockPos min, BlockPos max, boolean lazy) {
        return new Box(min, max) {
            @Override public BlockState desiredState(int x, int y, int z, BlockState current, List<BlockState> have) {
                return current != null && (keep(level, min.offset(x, y, z), current) || lazy && (fallsOff(current) || popsOff(level, min.offset(x, y, z), current, min.getY()))) ? current : AIR;
            }
        };
    }

    /** Only the listed blocks, used for one tree or one crafting table. */
    static ISchematic only(Set<BlockPos> blocks, BlockPos min, BlockPos max) {
        return new Box(min, max) {
            @Override public boolean inSchematic(int x, int y, int z, BlockState current) {
                return super.inSchematic(x, y, z, current) && blocks.contains(min.offset(x, y, z));
            }
            @Override public BlockState desiredState(int x, int y, int z, BlockState current, List<BlockState> have) {
                return AIR;
            }
        };
    }

    static ISchematic fill(BlockPos min, BlockPos max) {
        return new Box(min, max) {
            @Override public BlockState desiredState(int x, int y, int z, BlockState current, List<BlockState> have) {
                if (current != null && !current.canBeReplaced()) return current;
                for (BlockState s : have) if (FILL.contains(s.getBlock())) return s;
                return Blocks.DIRT.defaultBlockState();
            }
        };
    }

    static boolean isFill(Block b) { return FILL.contains(b); }
}
