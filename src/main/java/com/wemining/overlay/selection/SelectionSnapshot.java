package com.wemining.overlay.selection;

import java.util.List;

/**
 * 某一时刻 litematica 选区的不可变快照（PLAN §8.3 #8）。
 * <p>
 * 用不可变快照 + 版本号（signature）做变更检测，避免直接依赖 {@code AreaSelection} 的内部状态
 * （PLAN §4.1：只做值比较，最稳）。
 */
public final class SelectionSnapshot {
    /** 一个已归一化的整数包围盒（min/max 含端点，单位：方块）。 */
    public record BoxBounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        /** 用一个任意顺序的角点对构造（自动归一到 min/max）。 */
        public static BoxBounds of(int x1, int y1, int z1, int x2, int y2, int z2) {
            return new BoxBounds(Math.min(x1, x2), Math.min(y1, y2), Math.min(z1, z2),
                    Math.max(x1, x2), Math.max(y1, y2), Math.max(z1, z2));
        }

        public int sizeX() {
            return this.maxX - this.minX + 1;
        }

        public int sizeY() {
            return this.maxY - this.minY + 1;
        }

        public int sizeZ() {
            return this.maxZ - this.minZ + 1;
        }

        /** 方块总数（用于日志）。 */
        public long volume() {
            return (long) this.sizeX() * this.sizeY() * this.sizeZ();
        }

        public int centerX() {
            return (this.minX + this.maxX) >> 1;
        }

        public int centerY() {
            return (this.minY + this.maxY) >> 1;
        }

        public int centerZ() {
            return (this.minZ + this.maxZ) >> 1;
        }
    }

    /** 空快照，避免各处判 null。 */
    public static final SelectionSnapshot EMPTY = new SelectionSnapshot(List.of(), 0L);

    private final List<BoxBounds> boxes;
    private final long signature;

    public SelectionSnapshot(List<BoxBounds> boxes, long signature) {
        this.boxes = List.copyOf(boxes);
        this.signature = signature;
    }

    /** 全部子区域盒子的归一化结果；顺序与 litematica 的 {@code getAllSubRegionBoxes()} 一致。 */
    public List<BoxBounds> boxes() {
        return this.boxes;
    }

    /**
     * 用于变更检测的指纹：box 数 + 每个 box 的 6 个边界值（FNV-1a 64 位混入）。
     * <p>
     * 只做值比较，不依赖 {@code AreaSelection} 的内部 dirty 标记，因此对 litematica 的
     * 任何编辑路径都安全（PLAN §4.1）。空选区固定为 0，使"清空选区"也能量化成一次变更。
     */
    public long signature() {
        return this.signature;
    }

    public boolean isEmpty() {
        return this.boxes.isEmpty();
    }

    public int boxCount() {
        return this.boxes.size();
    }

    @Override
    public String toString() {
        return "SelectionSnapshot{boxes=" + this.boxes.size() + ", signature=" + this.signature
                + ", bounds=" + this.boxes + '}';
    }
}
