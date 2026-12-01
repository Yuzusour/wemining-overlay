package com.wemining.overlay.scan;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * chunkKey → {@link ChunkResult} 的缓存 + 脏集合（缓存单位是整区块）。
 * <p>
 * 全部方法只在客户端主线程被调用（扫描与渲染都在主线程），因此内部用普通
 * {@link HashMap}/{@link HashSet} 即可；渲染侧通过 {@link #keyArray()} 拿只读数组快照。
 */
public final class MatchCache {
    /**
     * 客户端全局唯一实例：{@link ScanCoordinator} 写入、{@code OverlayRenderer} 读取。
     */
    public static final MatchCache INSTANCE = new MatchCache();

    private final Map<Long, ChunkResult> results = new HashMap<>();
    private final Set<Long> dirty = new HashSet<>();

    /** 渲染侧用的键数组缓存：只在缓存变更后重建，避免每帧分配。 */
    private volatile long[] keyArray = new long[0];
    private volatile boolean keyArrayDirty = true;

    public MatchCache() {
        // 唯一实例是 INSTANCE；保留公开构造器以便将来做多世界隔离。
    }

    /** 未命中/未扫描返回 {@link ChunkResult#EMPTY}（不返回 null，调用方无需判空）。 */
    public ChunkResult get(long chunkKey) {
        return this.results.getOrDefault(chunkKey, ChunkResult.EMPTY);
    }

    public boolean contains(long chunkKey) {
        return this.results.containsKey(chunkKey);
    }

    public void put(long chunkKey, ChunkResult result) {
        this.results.put(chunkKey, result == null ? ChunkResult.EMPTY : result);
        this.dirty.remove(chunkKey);
        this.keyArrayDirty = true;
    }

    /** 标记该区块需要重扫。 */
    public void markDirty(long chunkKey) {
        this.dirty.add(chunkKey);
    }

    public boolean isDirty(long chunkKey) {
        return this.dirty.contains(chunkKey);
    }

    public void clear() {
        this.results.clear();
        this.dirty.clear();
        this.keyArrayDirty = true;
    }

    /**
     * 渲染热路径用的键快照：返回内部数组，**调用方只读**。
     * 变更时重建 + volatile 发布，渲染侧逐帧零分配。
     */
    public long[] keyArray() {
        if (this.keyArrayDirty) {
            final long[] array = new long[this.results.size()];
            int i = 0;

            for (Long key : this.results.keySet()) {
                array[i++] = key;
            }

            this.keyArray = array;
            this.keyArrayDirty = false;
        }

        return this.keyArray;
    }

    /** 当前脏集合的快照；由 {@link ScanCoordinator} 决定本轮重扫哪些。 */
    public List<Long> snapshotDirty() {
        return new ArrayList<>(this.dirty);
    }

    /** 取走全部脏标记（转移给调度器，避免脏集合无限增长）。 */
    public List<Long> drainDirty() {
        final List<Long> list = new ArrayList<>(this.dirty);
        this.dirty.clear();
        return list;
    }

    /** 已缓存的区块数。 */
    public int size() {
        return this.results.size();
    }

    /** 缓存里所有命中方块的总数（统计/日志用）。 */
    public int totalMatches() {
        int total = 0;

        for (ChunkResult result : this.results.values()) {
            total += result.count();
        }

        return total;
    }
}
