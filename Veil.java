package sarr;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.*;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.world.chunk.*;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import java.util.*;
import java.util.concurrent.*;

/** Rewrites what each player is sent. The real world and its chests are never changed. */
public class Veil extends PacketListenerAbstract {
    public static class Zone {
        final String world; final int x, y, z;
        Zone(String world, int x, int y, int z) { this.world = world; this.x = x; this.y = y; this.z = z; }
    }
    public static class View {
        volatile String world;
        volatile int cx, cz;
        volatile boolean under, bypass;
        final Set<Long> seen = Collections.newSetFromMap(new ConcurrentHashMap<Long, Boolean>()); // ores uncovered
        final List<Zone> zones = new CopyOnWriteArrayList<Zone>();
    }

    final Map<UUID, View> views = new ConcurrentHashMap<UUID, View>();
    volatile int baseRadius = 10, storageChunks = 4;
    volatile boolean hideDeep = true, limitStorage = true, hideOres = true;
    private final byte[] kind = new byte[1 << 16]; // 0 unknown, 1 other, 2 ore

    Veil() { super(PacketListenerPriority.HIGH); }

    View view(UUID id) {
        View v = views.get(id);
        if (v == null) { views.put(id, v = new View()); }
        return v;
    }

    static int dist(int x, int z, int cx, int cz) { return Math.max(Math.abs(x - cx), Math.abs(z - cz)); }
    boolean deep(View v, int cx, int cz) { return !hideDeep || v.world != null && v.under && dist(cx, cz, v.cx, v.cz) <= 1; }
    boolean near(View v, int cx, int cz) { return !limitStorage || v.world != null && dist(cx, cz, v.cx, v.cz) <= storageChunks; }

    boolean inZone(View v, int x, int y, int z) {
        for (Zone a : v.zones)
            if (a.world.equals(v.world) && Math.abs(x - a.x) <= baseRadius && Math.abs(y - a.y) <= baseRadius
                    && Math.abs(z - a.z) <= baseRadius) return true;
        return false;
    }

    static String name(WrappedBlockState s) { return s.getType().getName().toUpperCase(Locale.ROOT); }

    static boolean storage(String n) {
        return n.contains("CHEST") || n.contains("BARREL") || n.contains("SHULKER") || n.contains("HOPPER")
                || n.contains("FURNACE") || n.contains("SMOKER") || n.contains("DISPENSER")
                || n.contains("DROPPER") || n.contains("BREWING");
    }

    private static ClientVersion version() {
        return PacketEvents.getAPI().getServerManager().getVersion().toClientVersion();
    }

    private static int rock(ClientVersion cv, boolean deepslate) {
        String n = deepslate && cv.isNewerThanOrEquals(ClientVersion.V_1_17) ? "minecraft:deepslate" : "minecraft:stone";
        return WrappedBlockState.getByString(cv, n).getGlobalId();
    }

    static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    static boolean ore(String n) { return n.endsWith("_ORE") || n.endsWith("ANCIENT_DEBRIS"); }

    private boolean oreId(ClientVersion cv, int id) {
        if (id <= 0 || id >= kind.length) return false;
        if (kind[id] == 0) kind[id] = (byte) (ore(name(WrappedBlockState.getByGlobalId(cv, id))) ? 2 : 1);
        return kind[id] == 2;
    }

    // what a hidden ore looks like
    private static int cover(ClientVersion cv, String n, int y) {
        if (n.contains("NETHER") || n.contains("QUARTZ") || n.contains("DEBRIS"))
            return WrappedBlockState.getByString(cv, "minecraft:netherrack").getGlobalId();
        return rock(cv, y < 0 || n.contains("DEEPSLATE"));
    }

    /** Fake block id to send, or -1 to send the truth. */
    private int fake(View v, ClientVersion cv, int x, int y, int z, WrappedBlockState s) {
        if (y < 0 && !deep(v, x >> 4, z >> 4)) return rock(cv, true);
        String n = name(s);
        if (inZone(v, x, y, z) && !n.endsWith("AIR")) return rock(cv, true);
        if (hideOres && ore(n) && !v.seen.contains(key(x, y, z))) return cover(cv, n, y);
        if (storage(n) && !near(v, x >> 4, z >> 4)) return rock(cv, y < 0);
        return -1;
    }

    private boolean secret(View v, Vector3i p) {
        return (p.getY() < 0 && !deep(v, p.getX() >> 4, p.getZ() >> 4))
                || inZone(v, p.getX(), p.getY(), p.getZ()) || !near(v, p.getX() >> 4, p.getZ() >> 4);
    }

    @Override public void onPacketSend(PacketSendEvent e) {
        Object type = e.getPacketType();
        if (type != PacketType.Play.Server.CHUNK_DATA && type != PacketType.Play.Server.BLOCK_CHANGE
                && type != PacketType.Play.Server.MULTI_BLOCK_CHANGE && type != PacketType.Play.Server.BLOCK_ENTITY_DATA
                && type != PacketType.Play.Server.BLOCK_ACTION) return;
        UUID id = e.getUser().getUUID();
        if (id == null) return;
        View v = view(id);
        if (v.bypass) return;
        ClientVersion cv = version();

        if (type == PacketType.Play.Server.BLOCK_CHANGE) {
            WrapperPlayServerBlockChange w = new WrapperPlayServerBlockChange(e);
            Vector3i p = w.getBlockPosition();
            int f = fake(v, cv, p.getX(), p.getY(), p.getZ(), w.getBlockState());
            if (f >= 0) { w.setBlockID(f); e.markForReEncode(true); }
        } else if (type == PacketType.Play.Server.MULTI_BLOCK_CHANGE) {
            for (WrapperPlayServerMultiBlockChange.EncodedBlock b : new WrapperPlayServerMultiBlockChange(e).getBlocks()) {
                int f = fake(v, cv, b.getX(), b.getY(), b.getZ(), b.getBlockState(cv));
                if (f >= 0) { b.setBlockId(f); e.markForReEncode(true); }
            }
        } else if (type == PacketType.Play.Server.BLOCK_ENTITY_DATA) {
            if (secret(v, new WrapperPlayServerBlockEntityData(e).getPosition())) e.setCancelled(true);
        } else if (type == PacketType.Play.Server.BLOCK_ACTION) {
            if (secret(v, new WrapperPlayServerBlockAction(e).getBlockPosition())) e.setCancelled(true);
        } else chunk(e, v, cv);
    }

    private void chunk(PacketSendEvent e, View v, ClientVersion cv) {
        WrapperPlayServerChunkData w = new WrapperPlayServerChunkData(e);
        Column c = w.getColumn();
        int cx = c.getX(), cz = c.getZ(), minY = e.getUser().getMinWorldHeight();
        BaseChunk[] secs = c.getChunks();
        boolean changed = false;
        for (int i = 0; i < secs.length; i++) {
            BaseChunk s = secs[i];
            int base = minY + i * 16;
            if (s == null) continue;
            boolean hide = base < 0 && !deep(v, cx, cz);
            boolean zoned = false;
            for (Zone a : v.zones)
                zoned |= a.world.equals(v.world) && Math.abs(a.y - (base + 8)) <= baseRadius + 8
                        && dist(cx, cz, a.x >> 4, a.z >> 4) <= (baseRadius >> 4) + 1;
            if (hideOres && !hide && !s.isEmpty())
                for (int x = 0; x < 16; x++) for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) {
                    int id = s.getBlockId(x, y, z);
                    if (oreId(cv, id) && !v.seen.contains(key(cx * 16 + x, base + y, cz * 16 + z))) {
                        s.set(cv, x, y, z, cover(cv, name(WrappedBlockState.getByGlobalId(cv, id)), base + y));
                        changed = true;
                    }
                }
            if (!hide && !zoned) continue;
            int rock = rock(cv, true);
            for (int x = 0; x < 16; x++) for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) {
                if (hide || (inZone(v, cx * 16 + x, base + y, cz * 16 + z) && !name(s.get(cv, x, y, z)).endsWith("AIR"))) {
                    s.set(cv, x, y, z, rock);
                    changed = true;
                }
            }
        }
        List<TileEntity> keep = new ArrayList<TileEntity>();
        for (TileEntity t : c.getTileEntities()) {
            int x = t.getX() & 15, y = t.getY(), z = t.getZ() & 15, i = (y - minY) >> 4;
            boolean drop = (y < 0 && !deep(v, cx, cz)) || inZone(v, cx * 16 + x, y, cz * 16 + z);
            if (!drop && !near(v, cx, cz) && i >= 0 && i < secs.length && secs[i] != null
                    && storage(name(secs[i].get(cv, x, (y - minY) & 15, z)))) {
                secs[i].set(cv, x, (y - minY) & 15, z, rock(cv, y < 0));
                drop = true;
            }
            if (drop) changed = true; else keep.add(t);
        }
        if (!changed) return;
        w.setColumn(rebuild(c, keep.toArray(new TileEntity[0])));
        e.markForReEncode(true);
    }

    private static Column rebuild(Column c, TileEntity[] t) {
        int x = c.getX(), z = c.getZ();
        boolean f = c.isFullChunk();
        BaseChunk[] s = c.getChunks();
        if (c.getHeightmaps() != null && !c.getHeightmaps().isEmpty()) return new Column(x, z, f, s, t, c.getHeightmaps());
        int[] ints = c.getBiomeDataInts();
        byte[] bytes = c.getBiomeDataBytes();
        if (c.hasHeightMaps() && c.getHeightMaps() != null) {
            if (ints != null) return new Column(x, z, f, s, t, c.getHeightMaps(), ints);
            if (bytes != null) return new Column(x, z, f, s, t, c.getHeightMaps(), bytes);
            return new Column(x, z, f, s, t, c.getHeightMaps());
        }
        if (bytes != null) return new Column(x, z, f, s, t, bytes);
        if (ints != null) return new Column(x, z, f, s, t, ints);
        return new Column(x, z, f, s, t);
    }
}
