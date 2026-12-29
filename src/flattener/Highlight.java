package flattener;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/** Paints every visible side of the blocks that will be dug in the chosen color. */
final class Highlight {
    private static final double GAP = 0.01, RANGE = 128;
    private record Face(Vec3 a, Vec3 b, Direction side) {}
    private List<Face> faces = List.of();

    void clear() { faces = List.of(); }
    int size() { return faces.size(); }

    /** Neighbouring sides in a row become one strip, which keeps big hills cheap to draw. */
    void update(Level level, BlockPos min, BlockPos max) {
        int w = max.getX() - min.getX() + 1, h = max.getY() - min.getY() + 1, l = max.getZ() - min.getZ() + 1;
        boolean[] dig = new boolean[w * h * l];
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int y = 0; y < h; y++) for (int z = 0; z < l; z++) for (int x = 0; x < w; x++)
            dig[(y * l + z) * w + x] = Area.isWork(level, p.set(min.getX() + x, min.getY() + y, min.getZ() + z), min.getY());
        List<Face> out = new ArrayList<>();
        for (Direction d : Direction.values()) {
            if (d == Direction.DOWN) continue;
            boolean alongZ = d.getAxis() == Direction.Axis.X;
            int rows = alongZ ? w : l, len = alongZ ? l : w;
            for (int y = 0; y < h; y++) for (int r = 0; r < rows; r++) {
                int from = -1;
                for (int i = 0; i <= len; i++) {
                    boolean show = false;
                    if (i < len) {
                        int x = alongZ ? r : i, z = alongZ ? i : r;
                        if (dig[(y * l + z) * w + x]) {
                            int nx = x + d.getStepX(), ny = y + d.getStepY(), nz = z + d.getStepZ();
                            boolean inside = nx >= 0 && nx < w && ny < h && nz >= 0 && nz < l;
                            show = inside ? !dig[(ny * l + nz) * w + nx]
                                : !level.getBlockState(p.set(min.getX() + nx, min.getY() + ny, min.getZ() + nz)).isSolidRender();
                        }
                    }
                    if (show && from < 0) from = i;
                    if (!show && from >= 0) { out.add(strip(min, d, y, r, from, i, alongZ)); from = -1; }
                }
            }
        }
        faces = out;
    }

    private static Face strip(BlockPos min, Direction d, int y, int r, int from, int to, boolean alongZ) {
        double x0 = min.getX() + (alongZ ? r : from), x1 = min.getX() + (alongZ ? r + 1 : to);
        double z0 = min.getZ() + (alongZ ? from : r), z1 = min.getZ() + (alongZ ? to : r + 1);
        double y0 = min.getY() + y, y1 = y0 + 1;
        switch (d) {
            case UP -> y0 = y1 = y1 + GAP;
            case EAST -> x0 = x1 = x1 + GAP;
            case WEST -> x0 = x1 = x0 - GAP;
            case SOUTH -> z0 = z1 = z1 + GAP;
            default -> z0 = z1 = z0 - GAP;
        }
        return new Face(new Vec3(x0, y0, z0), new Vec3(x1, y1, z1), d);
    }

    /** Must run inside the client tick: the game collects these boxes afresh every tick. */
    void draw(Vec3 eye) {
        if (!Options.preview || faces.isEmpty()) return;
        GizmoStyle style = GizmoStyle.strokeAndFill(0xC0000000 | Options.color.rgb, 1.5f, 0x50000000 | Options.color.rgb);
        for (Face f : faces) if (f.a.distanceToSqr(eye) < RANGE * RANGE || f.b.distanceToSqr(eye) < RANGE * RANGE)
            Gizmos.rect(f.a, f.b, f.side, style);
    }
}
