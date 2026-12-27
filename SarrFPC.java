package sarr;

import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.potion.PotionEffect;
import java.io.File;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

public class SarrFPC extends JavaPlugin implements Listener, PluginMessageListener {
    private final Set<UUID> suspicious = new HashSet<UUID>();
    private final Map<UUID, List<String>> raids = new HashMap<UUID, List<String>>();
    private final Map<UUID, Set<UUID>> trust = new HashMap<UUID, Set<UUID>>();
    // chunk key -> "x,y,z" -> who placed it
    private final Map<String, Map<String, UUID>> placed = new HashMap<String, Map<String, UUID>>();
    private final Map<UUID, int[]> digs = new HashMap<UUID, int[]>();
    private final Map<UUID, Long> digTime = new HashMap<UUID, Long>(), exempt = new HashMap<UUID, Long>();
    private final Map<UUID, Integer> air = new HashMap<UUID, Integer>(), vl = new HashMap<UUID, Integer>();
    private final Map<UUID, Long> lastChat = new ConcurrentHashMap<UUID, Long>();
    private final Map<UUID, String> lastMsg = new ConcurrentHashMap<UUID, String>();
    private final Map<UUID, Integer> repeats = new ConcurrentHashMap<UUID, Integer>(), strikes = new ConcurrentHashMap<UUID, Integer>();
    private Veil veil;
    final Map<UUID, List<String>> history = new HashMap<UUID, List<String>>();
    boolean exempted(Player p) {
        Long t = exempt.get(p.getUniqueId());
        return t != null && t > System.currentTimeMillis();
    }
    private final Set<String> unseen = new HashSet<String>();
    private final Set<Runnable> stashes = new LinkedHashSet<Runnable>();
    private final Set<String> dormant = new HashSet<String>();
    private final Set<String> paid = new HashSet<String>();
    private static final Pattern AD = Pattern.compile("(\\d{1,3}\\.){3}\\d{1,3}|discord\\.gg/|\\b[\\w-]+\\.(com|net|org|gg|xyz)\\b");

    @Override public void onEnable() {
        saveDefaultConfig();
        load();
        getServer().getPluginManager().registerEvents(this, this);
        Checks checks = new Checks(this);
        getServer().getPluginManager().registerEvents(checks, this);
        getCommand("freeze").setExecutor(checks);
        getCommand("history").setExecutor(checks);
        Extras extras = new Extras(this, checks);
        getServer().getPluginManager().registerEvents(new Wurst(this, checks), this);
        Menu menu = new Menu(this);
        getServer().getPluginManager().registerEvents(extras, this);
        getServer().getPluginManager().registerEvents(menu, this);
        getCommand("cheatban").setExecutor(extras);
        Guard guard = new Guard(this, extras);
        getServer().getPluginManager().registerEvents(guard, this);
        getCommand("pop").setExecutor(guard);
        getCommand("sarrmenu").setExecutor(menu);
        veil = new Veil();
        apply();
        com.github.retrooper.packetevents.PacketEvents.getAPI().getEventManager().registerListener(veil);
        for (String ch : new String[]{"MC|Brand", "minecraft:brand"}) {
            try { getServer().getMessenger().registerIncomingPluginChannel(this, ch, this); }
            catch (Exception ignored) { }
        }
        Bukkit.getScheduler().runTaskTimer(this, new Runnable() { public void run() {
            for (Player p : Bukkit.getOnlinePlayers()) update(p);
        }}, 5L, 5L);
        Bukkit.getScheduler().runTaskTimer(this, new Runnable() { public void run() { vl.clear(); strikes.clear(); }}, 1200L, 1200L);
        Bukkit.getScheduler().runTaskTimer(this, new Runnable() { public void run() { save(); }}, 6000L, 6000L);
    }

    @Override public void onDisable() {
        for (Runnable r : new ArrayList<Runnable>(stashes)) r.run(); // never leave a stash behind
        save();
    }

    boolean on(String module) { return getConfig().getBoolean("module." + module); }

    void apply() {
        veil.baseRadius = getConfig().getInt("base-radius");
        veil.storageChunks = getConfig().getInt("storage-chunks");
        veil.hideDeep = on("deepslate");
        veil.limitStorage = on("storage-limit");
        veil.hideOres = on("anti-xray");
        if (!on("base-hiding")) for (Veil.View v : veil.views.values()) v.zones.clear();
    }

    void markSuspicious(Player p, String why) {
        suspicious.add(p.getUniqueId());
        alert(p.getName() + " added to /suspicious, " + why);
        save();
    }

    void alert(String msg) {
        getLogger().info(msg);
        for (Player s : Bukkit.getOnlinePlayers()) if (s.hasPermission("sarr.staff")) s.sendMessage(ChatColor.RED + "[SARR] " + ChatColor.WHITE + msg);
    }

    private void kickLater(final Player p, final String why) {
        getLogger().info("Kicking " + p.getName() + ": " + why);
        Bukkit.getScheduler().runTask(this, new Runnable() { public void run() { p.kickPlayer("SARR FPC: " + why); }});
    }

    void flag(Player p, String why) {
        List<String> h = history.get(p.getUniqueId());
        if (h == null) history.put(p.getUniqueId(), h = new ArrayList<String>());
        h.add(why);
        if (h.size() > 10) h.remove(0);
        UUID id = p.getUniqueId();
        int n = vl.containsKey(id) ? vl.get(id) + 1 : 1;
        vl.put(id, n);
        if (n % 5 == 1) alert(p.getName() + " flagged: " + why + " (x" + n + ")");
        if (n == getConfig().getInt("kick-violations")) kickLater(p, "impossible " + why);
    }

    // ---------- movement and reach ----------
    private void exempt(Player p) { exempt.put(p.getUniqueId(), System.currentTimeMillis() + 3000); air.remove(p.getUniqueId()); }

    @EventHandler public void onVelocity(PlayerVelocityEvent e) { exempt(e.getPlayer()); }
    @EventHandler public void onDamage(EntityDamageEvent e) { if (e.getEntity() instanceof Player) exempt((Player) e.getEntity()); }
    @EventHandler public void onTeleport(PlayerTeleportEvent e) {
        if (e.getCause() != PlayerTeleportEvent.TeleportCause.UNKNOWN) exempt(e.getPlayer());
    }

    boolean is(Player p, String method) {
        try { return (Boolean) Player.class.getMethod(method).invoke(p); } catch (Exception e) { return false; }
    }

    boolean nearGround(Location l) {
        for (double x = -0.4; x <= 0.4; x += 0.4) for (double z = -0.4; z <= 0.4; z += 0.4)
            for (double y = 0; y >= -1.5; y -= 0.5)
                if (!l.clone().add(x, y, z).getBlock().getType().name().endsWith("AIR")) return true;
        return false;
    }

    @EventHandler(ignoreCancelled = true) public void onMove(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        UUID id = p.getUniqueId();
        String mode = p.getGameMode().name();
        if (!on("movement") || p.hasPermission("sarr.bypass") || mode.equals("CREATIVE") || mode.equals("SPECTATOR") || p.getAllowFlight()
                || p.isInsideVehicle() || is(p, "isGliding") || is(p, "isRiptiding")) return;
        Long until = exempt.get(id);
        if (until != null && until > System.currentTimeMillis()) return;
        double boost = 1;
        for (PotionEffect f : p.getActivePotionEffects()) {
            String n = f.getType().getName();
            if (n.contains("JUMP") || n.equals("LEVITATION")) return;
            if (n.equals("SPEED")) boost += 0.2 * (f.getAmplifier() + 1);
        }
        double dx = e.getTo().getX() - e.getFrom().getX(), dz = e.getTo().getZ() - e.getFrom().getZ();
        if (Math.sqrt(dx * dx + dz * dz) > getConfig().getDouble("max-speed") * boost) {
            flag(p, "speed");
            e.setTo(e.getFrom());
            return;
        }
        if (e.getTo().getY() >= e.getFrom().getY() && !nearGround(e.getTo())) {
            int n = air.containsKey(id) ? air.get(id) + 1 : 1;
            air.put(id, n);
            if (n > 40) { flag(p, "flight"); e.setTo(e.getFrom()); }
        } else air.remove(id);
    }

    @EventHandler(ignoreCancelled = true) public void onHit(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player) || !(e.getEntity() instanceof Player)) return;
        if (e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        Player a = (Player) e.getDamager();
        if (!on("combat") || a.getGameMode() == GameMode.CREATIVE || a.hasPermission("sarr.bypass")) return;
        if (a.getEyeLocation().distance(((Player) e.getEntity()).getEyeLocation()) > getConfig().getDouble("max-reach")) {
            e.setCancelled(true);
            flag(a, "reach");
        }
    }

    // ---------- digging, raids, masking ----------
    private String chunkKey(World w, int cx, int cz) { return w.getName() + "," + cx + "," + cz; }
    private String pos(Block b) { return b.getX() + "," + b.getY() + "," + b.getZ(); }

    private UUID owner(Block b) {
        Map<String, UUID> m = placed.get(chunkKey(b.getWorld(), b.getX() >> 4, b.getZ() >> 4));
        return m == null ? null : m.get(pos(b));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) public void onPlace(BlockPlaceEvent e) {
        Block b = e.getBlock();
        String k = chunkKey(b.getWorld(), b.getX() >> 4, b.getZ() >> 4);
        if (!placed.containsKey(k)) placed.put(k, new HashMap<String, UUID>());
        placed.get(k).put(pos(b), e.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) public void onBreak(BlockBreakEvent e) {
        Player p = e.getPlayer();
        Block b = e.getBlock();
        UUID id = p.getUniqueId();
        for (BlockFace f : new BlockFace[]{BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST})
            reveal(p, b.getRelative(f));
        findBase(p, b);
        Map<String, UUID> m = placed.get(chunkKey(b.getWorld(), b.getX() >> 4, b.getZ() >> 4));
        if (m != null) m.remove(pos(b));
    }

    @SuppressWarnings("deprecation")
    private void reveal(Player p, Block b) {
        if (!Veil.ore(b.getType().name())) return;
        if (veil.view(p.getUniqueId()).seen.add(Veil.key(b.getX(), b.getY(), b.getZ())))
            p.sendBlockChange(b.getLocation(), b.getType(), (byte) 0);
    }

    private void track(Player p, Block b) {
        UUID id = p.getUniqueId();
        Location l = p.getLocation();
        if (id.equals(owner(b)) || b.getX() != l.getBlockX() || b.getZ() != l.getBlockZ() || b.getY() > l.getY()) return;
        int[] d = digs.get(id); // x, z, lastY, depth
        long now = System.currentTimeMillis();
        boolean same = d != null && d[0] == b.getX() && d[1] == b.getZ() && b.getY() < d[2] && now - digTime.get(id) < 15000;
        digs.put(id, new int[]{b.getX(), b.getZ(), b.getY(), same ? d[3] + 1 : 1});
        digTime.put(id, now);
    }

    private void findBase(Player p, Block b) {
        UUID id = p.getUniqueId(), placer = owner(b);
        if (placer != null && !placer.equals(id) && straight(p, b)) raid(p, placer, b);
        for (int x = -4; x <= 4; x++) for (int y = -4; y <= 4; y++) for (int z = -4; z <= 4; z++) {
            Block n = b.getRelative(x, y, z);
            UUID o = owner(n);
            if (o != null && !o.equals(id) && n.getState() instanceof InventoryHolder) raid(p, o, n);
        }
    }

    private boolean straight(Player p, Block at) {
        int[] d = digs.get(p.getUniqueId());
        return d != null && !p.hasPermission("sarr.bypass") && p.getGameMode() != GameMode.CREATIVE
                && d[3] >= getConfig().getInt("dig-down-depth", 5)
                && System.currentTimeMillis() - digTime.get(p.getUniqueId()) < 30000
                && Math.abs(d[0] - at.getX()) <= 8 && Math.abs(d[1] - at.getZ()) <= 8;
    }

    // A flagged player cannot loot or break the base while it is hidden from them.
    private boolean locked(Player p, Block b) {
        Veil.View v = veil.view(p.getUniqueId());
        return veil.inZone(v, b.getX(), b.getY(), b.getZ())
                && (owner(b) != null || b.getState() instanceof InventoryHolder || b.getType().name().equals("ENDER_CHEST"));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true) public void guardBreak(BlockBreakEvent e) {
        Player p = e.getPlayer();
        Block b = e.getBlock();
        track(p, b);
        if (straight(p, b)) findBase(p, b);
        if (!veil.inZone(veil.view(p.getUniqueId()), b.getX(), b.getY(), b.getZ())) return;
        e.setCancelled(true); // the real block and anything inside it stay put
        if (paid.add(p.getUniqueId() + ":" + b.getWorld().getName() + "," + pos(b))) {
            Material m = Material.matchMaterial("DEEPSLATE");
            for (ItemStack left : p.getInventory().addItem(new ItemStack(m != null ? m : Material.STONE)).values())
                p.getWorld().dropItem(p.getLocation(), left);
        }
    }

    // TNT, crystals and beds cannot break open a hidden base either.
    @EventHandler(ignoreCancelled = true) public void onBoom(EntityExplodeEvent e) { shield(e.blockList()); }
    @EventHandler(ignoreCancelled = true) public void onBlockBoom(BlockExplodeEvent e) { shield(e.blockList()); }

    private void shield(List<Block> blocks) {
        for (Iterator<Block> it = blocks.iterator(); it.hasNext();) {
            Block b = it.next();
            for (Veil.View v : veil.views.values())
                if (b.getWorld().getName().equals(v.world) && veil.inZone(v, b.getX(), b.getY(), b.getZ())) { it.remove(); break; }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST) public void guardOpen(PlayerInteractEvent e) {
        if (e.getAction() == Action.RIGHT_CLICK_BLOCK && e.getClickedBlock() != null && locked(e.getPlayer(), e.getClickedBlock()))
            e.setCancelled(true);
    }

    @EventHandler public void onOpen(PlayerInteractEvent e) {
        Block b = e.getClickedBlock();
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || b == null || e.useInteractedBlock() == Event.Result.DENY) return;
        UUID o = owner(b);
        if (o != null && !o.equals(e.getPlayer().getUniqueId()) && b.getState() instanceof InventoryHolder) raid(e.getPlayer(), o, b);
    }

    private void raid(Player p, UUID victim, Block at) {
        if (trust.containsKey(victim) && trust.get(victim).contains(p.getUniqueId())) return;
        if (p.getGameMode() == GameMode.CREATIVE) return;
        final boolean dug = straight(p, at);
        if (dug) hideBase(p, at);
        List<String> list = raids.get(p.getUniqueId());
        if (list == null) raids.put(p.getUniqueId(), list = new ArrayList<String>());
        for (String s : list) { // same owner within 64 blocks counts as the same base
            String[] a = s.split(",");
            if (a[0].equals(victim.toString()) && a[1].equals(at.getWorld().getName())
                    && Math.abs(Integer.parseInt(a[2]) - at.getX()) < 64 && Math.abs(Integer.parseInt(a[3]) - at.getZ()) < 64) return;
        }
        list.add(victim + "," + at.getWorld().getName() + "," + at.getX() + "," + at.getZ());
        if (!dug) alert(p.getName() + " found a base at " + pos(at) + " (bases: " + list.size() + ")");
        save();
    }

    private void hideBase(final Player p, Block at) {
        Veil.View v = veil.view(p.getUniqueId());
        if (veil.inZone(v, at.getX(), at.getY(), at.getZ()) || (!on("base-hiding") && suspicious.contains(p.getUniqueId()))) return;
        if (on("base-hiding")) v.zones.add(new Veil.Zone(at.getWorld().getName(), at.getX(), at.getY(), at.getZ()));
        suspicious.add(p.getUniqueId());
        alert(p.getName() + " dug straight down into a base at " + pos(at) + ", added to /suspicious");
        final World w = at.getWorld();
        final int cx = at.getX() >> 4, cz = at.getZ() >> 4, r = (veil.baseRadius >> 4) + 1;
        Bukkit.getScheduler().runTask(this, new Runnable() { public void run() {
            for (int x = -r; x <= r; x++) for (int z = -r; z <= r; z++)
                if (w.isChunkLoaded(cx + x, cz + z)) w.refreshChunk(cx + x, cz + z);
        }});
        save();
    }

    // Tracks what each player is close enough to see, and resends chunks when that changes.
    @SuppressWarnings("deprecation")
    private void update(Player p) {
        Veil.View v = veil.view(p.getUniqueId());
        v.bypass = p.hasPermission("sarr.bypass");
        Location l = p.getLocation();
        World w = l.getWorld();
        int cx = l.getBlockX() >> 4, cz = l.getBlockZ() >> 4;
        boolean under = l.getY() < 8;
        for (Veil.Zone a : v.zones)
            if (!a.world.equals(w.getName()) || Veil.dist(cx, cz, a.x >> 4, a.z >> 4) > Bukkit.getViewDistance() + 1)
                v.zones.remove(a); // out of render range: the real base shows next time

        for (Player o : Bukkit.getOnlinePlayers()) {
            if (o.equals(p)) continue;
            boolean hide = !v.bypass && o.getWorld().equals(w) && o.getLocation().getY() < 0
                    && o.getLocation().distance(l) > 24;
            String key = p.getUniqueId() + ":" + o.getUniqueId();
            if (hide && unseen.add(key)) p.hidePlayer(o);
            else if (!hide && unseen.remove(key)) p.showPlayer(o);
        }

        boolean sameWorld = w.getName().equals(v.world);
        if (!sameWorld) v.seen.clear();
        else if (on("anti-xray")) { // uncover ores right next to you
            int d = getConfig().getInt("ore-reveal-distance");
            for (int x = -d; x <= d; x++) for (int y = -d; y <= d + 1; y++) for (int z = -d; z <= d; z++)
                reveal(p, l.getBlock().getRelative(x, y, z));
        }
        int ox = v.cx, oz = v.cz, r = veil.storageChunks;
        boolean was = v.under;
        if (sameWorld && ox == cx && oz == cz && was == under) return;
        v.cx = cx; v.cz = cz; v.under = under; v.world = w.getName();
        Set<String> done = new HashSet<String>();
        for (int[] c : new int[][]{{cx, cz}, sameWorld ? new int[]{ox, oz} : new int[]{cx, cz}})
            for (int x = c[0] - r; x <= c[0] + r; x++) for (int z = c[1] - r; z <= c[1] + r; z++) {
                if (!done.add(x + "," + z) || !w.isChunkLoaded(x, z)) continue;
                boolean deepChanged = (sameWorld && was && Veil.dist(x, z, ox, oz) <= 1) != veil.deep(v, x, z);
                boolean nearChanged = (sameWorld && Veil.dist(x, z, ox, oz) <= r) != veil.near(v, x, z);
                if (deepChanged || nearChanged && w.getChunkAt(x, z).getTileEntities().length > 0) w.refreshChunk(x, z);
            }
    }

    // ---------- staff stashes ----------
    private static Material mat(String... names) {
        for (String n : names) { Material m = Material.matchMaterial(n); if (m != null) return m; }
        return Material.STONE;
    }

    private void remember(Block b, UUID owner) {
        String k = chunkKey(b.getWorld(), b.getX() >> 4, b.getZ() >> 4);
        if (!placed.containsKey(k)) placed.put(k, new HashMap<String, UUID>());
        placed.get(k).put(pos(b), owner);
    }

    private void stash(Player p, String size) {
        int h = size.equals("small") ? 3 : size.equals("medium") ? 7 : size.equals("big") ? 20 : 0; // half width
        if (!on("stash")) { p.sendMessage("[SARR] Stashes are turned off"); return; }
        if (h == 0) { p.sendMessage("/spawn stash <small|medium|big>"); return; }
        int top = h == 3 ? 3 : 5, t = h == 7 ? 1 : 0; // t = obsidian layer outside
        Block c = p.getLocation().getBlock();
        final List<BlockState> before = new ArrayList<BlockState>(); // the original terrain
        for (int x = -h - t; x <= h + t; x++) for (int y = -1 - t; y <= top + t; y++) for (int z = -h - t; z <= h + t; z++) {
            Block b = c.getRelative(x, y, z);
            BlockState old = b.getState();
            if (owner(b) != null || old instanceof InventoryHolder) {
                p.sendMessage("[SARR] A chest or player block is in the way at " + pos(b) + ". Move and try again.");
                return;
            }
            before.add(old);
        }
        final UUID id = UUID.randomUUID(); // each stash counts as its own base
        Material wall = mat("DEEPSLATE_TILES", "SMOOTH_BRICK"), obsidian = mat("OBSIDIAN"), air = mat("AIR");
        for (int x = -h - t; x <= h + t; x++) for (int y = -1 - t; y <= top + t; y++) for (int z = -h - t; z <= h + t; z++) {
            Block b = c.getRelative(x, y, z);
            boolean outer = Math.abs(x) > h || Math.abs(z) > h || y < -1 || y > top;
            boolean shell = Math.abs(x) == h || Math.abs(z) == h || y == -1 || y == top;
            b.setType(outer ? obsidian : shell ? wall : air);
            if (y >= top && (outer || shell)) remember(b, id); // roof, so digging in is noticed
        }
        if (h == 3) {
            spawner(c.getRelative(0, 0, 2), false);
            for (int x = -2; x <= 2; x += 4) for (int z = -2; z <= 2; z += 2) chest(c.getRelative(x, 0, z), id);
        } else if (h == 7) {
            for (int x = -6; x <= 6; x++) for (int y = 0; y < top; y++)
                if (Math.abs(x) > 1 || y > 2) c.getRelative(x, y, 2).setType(wall); // second room with doorway
            for (int x = -5; x <= 5; x += 2) for (int y = 0; y <= 1; y++) chest(c.getRelative(x, y, 6), id);
            c.getRelative(-6, 0, -6).setType(mat("CRAFTING_TABLE", "WORKBENCH"));
            c.getRelative(-6, 0, -5).setType(mat("FURNACE"));
            c.getRelative(-6, 0, -4).setType(mat("FURNACE"));
            for (int x = -4; x <= 4; x += 8) for (int z = -4; z <= 4; z += 8) c.getRelative(x, top, z).setType(mat("SEA_LANTERN"));
        } else {
            for (int z = -18; z <= 18; z += 3) {
                boolean spawners = (z + 18) / 3 % 3 == 2;
                for (int x = -18; x <= 18; x += spawners ? 4 : 2) {
                    if (x == 0 && z == 0) continue; // you are standing here
                    if (spawners) spawner(c.getRelative(x, 0, z), true); else chest(c.getRelative(x, 0, z), id);
                }
            }
            for (int x = -18; x <= 18; x += 6) for (int z = -18; z <= 18; z += 6) c.getRelative(x, top, z).setType(mat("SEA_LANTERN"));
        }
        save();
        final Location home = p.getLocation();
        final int minutes = getConfig().getInt("stash-minutes", 10);
        Runnable undo = new Runnable() { public void run() {
            if (stashes.remove(this)) restore(before, home);
        }};
        stashes.add(undo);
        Bukkit.getScheduler().runTaskLater(this, undo, 1200L * minutes);
        p.sendMessage("[SARR] " + size + " stash built. It despawns in " + minutes + " minutes.");
    }

    private void restore(List<BlockState> before, Location home) {
        Set<String> area = new HashSet<String>();
        for (BlockState old : before) area.add(pos(old.getBlock()));
        for (Player o : home.getWorld().getPlayers()) // so nobody is buried
            if (area.contains(pos(o.getLocation().getBlock()))) o.teleport(home);
        for (BlockState old : before) {
            Block b = old.getBlock();
            BlockState now = b.getState();
            if (now instanceof InventoryHolder) ((InventoryHolder) now).getInventory().clear();
            Map<String, UUID> m = placed.get(chunkKey(b.getWorld(), b.getX() >> 4, b.getZ() >> 4));
            if (m != null) m.remove(pos(b));
            dormant.remove(b.getWorld().getName() + "," + pos(b));
            old.update(true, false);
        }
        save();
        alert("Stash at " + pos(home.getBlock()) + " despawned");
    }

    private void chest(Block b, UUID id) { b.setType(mat("CHEST")); remember(b, id); }

    private void spawner(Block b, boolean off) {
        b.setType(mat("SPAWNER", "MOB_SPAWNER"));
        if (!off) return;
        dormant.add(b.getWorld().getName() + "," + pos(b));
        try {
            BlockState st = b.getState();
            CreatureSpawner.class.getMethod("setRequiredPlayerRange", int.class).invoke(st, 0);
            st.update();
        } catch (Exception ignored) { } // older servers: the spawn event below still blocks mobs
    }

    @EventHandler(ignoreCancelled = true) public void onSpawner(SpawnerSpawnEvent e) {
        if (e.getSpawner() == null) return;
        Block b = e.getSpawner().getBlock();
        if (dormant.contains(b.getWorld().getName() + "," + pos(b))) e.setCancelled(true);
    }

    // ---------- chat ----------
    @EventHandler(ignoreCancelled = true) public void onChat(AsyncPlayerChatEvent e) {
        final Player p = e.getPlayer();
        if (!on("chat") || p.hasPermission("sarr.bypass")) return;
        UUID id = p.getUniqueId();
        String msg = e.getMessage().toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        int rep = msg.equals(lastMsg.get(id)) ? repeats.get(id) + 1 : 1;
        String why = null;
        if (lastChat.containsKey(id) && now - lastChat.get(id) < getConfig().getLong("chat-cooldown-ms")) why = "slow down";
        else if (rep >= 3) why = "no repeating";
        else if (AD.matcher(msg).find()) why = "no advertising";
        else for (String w : getConfig().getStringList("blocked-words")) if (msg.contains(w.toLowerCase(Locale.ROOT))) why = "blocked word";
        lastChat.put(id, now); lastMsg.put(id, msg); repeats.put(id, rep);
        if (why == null) return;
        e.setCancelled(true);
        p.sendMessage(ChatColor.RED + "[SARR] " + why);
        int n = strikes.containsKey(id) ? strikes.get(id) + 1 : 1;
        strikes.put(id, n);
        if (n == 5) kickLater(p, "spam / chat rules");
    }

    // ---------- client detection ----------
    private void checkClient(Player p, String info) {
        if (!on("clients")) return;
        getLogger().info("Client info " + p.getName() + ": " + info);
        for (String sig : getConfig().getStringList("client-signatures"))
            if (info.toLowerCase(Locale.ROOT).contains(sig.toLowerCase(Locale.ROOT))) {
                alert(p.getName() + " matches client signature '" + sig + "'");
                if (getConfig().getBoolean("kick-on-signature")) kickLater(p, "blocked client");
                return;
            }
    }

    public void onPluginMessageReceived(String channel, Player p, byte[] data) { checkClient(p, "brand " + new String(data)); }
    @EventHandler public void onChannel(PlayerRegisterChannelEvent e) { checkClient(e.getPlayer(), "channel " + e.getChannel()); }
    @EventHandler public void onJoin(PlayerJoinEvent e) { exempt(e.getPlayer()); update(e.getPlayer()); }
    @EventHandler public void onQuit(PlayerQuitEvent e) { 
        veil.view(e.getPlayer().getUniqueId()).world = null;
        for (Iterator<String> it = unseen.iterator(); it.hasNext();)
            if (it.next().contains(e.getPlayer().getUniqueId().toString())) it.remove();
    }

    // ---------- commands ----------
    private String name(UUID id) { String n = Bukkit.getOfflinePlayer(id).getName(); return n == null ? id.toString() : n; }

    @SuppressWarnings("deprecation")
    @Override public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (c.getName().equals("spawn")) {
            if (s instanceof Player && a.length == 2 && a[0].equalsIgnoreCase("stash")) stash((Player) s, a[1].toLowerCase(Locale.ROOT));
            else s.sendMessage("/spawn stash <small|medium|big> (in game)");
            return true;
        }
        if (c.getName().equals("trust")) {
            if (!(s instanceof Player) || a.length != 1) return false;
            UUID me = ((Player) s).getUniqueId(), them = Bukkit.getOfflinePlayer(a[0]).getUniqueId();
            if (!trust.containsKey(me)) trust.put(me, new HashSet<UUID>());
            boolean added = trust.get(me).add(them);
            if (!added) trust.get(me).remove(them);
            s.sendMessage("[SARR] " + a[0] + (added ? " is now trusted" : " is no longer trusted"));
            save();
            return true;
        }
        boolean sus = c.getName().equals("suspicious");
        if (a.length == 2 && a[0].equalsIgnoreCase("clear")) {
            UUID id = Bukkit.getOfflinePlayer(a[1]).getUniqueId();
            if (sus) { suspicious.remove(id); veil.view(id).zones.clear(); } else raids.remove(id);
            save();
            s.sendMessage("[SARR] Cleared " + a[1] + (sus ? " (rejoin to see real blocks)" : ""));
            return true;
        }
        s.sendMessage(ChatColor.GOLD + (sus ? "Suspicious players:" : "Raiders:"));
        if (sus) for (UUID id : suspicious) if (Bukkit.getPlayer(id) != null) s.sendMessage(" - " + name(id) + ": " + (raids.containsKey(id) ? raids.get(id).size() : 0) + " bases");
        else for (Map.Entry<UUID, List<String>> en : raids.entrySet()) if (!suspicious.contains(en.getKey())) s.sendMessage(" - " + name(en.getKey()) + ": " + en.getValue().size() + " bases");
        return true;
    }

    // ---------- storage ----------
    private void load() {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(new File(getDataFolder(), "data.yml"));
        for (String s : y.getStringList("suspicious")) suspicious.add(UUID.fromString(s));
        if (y.isConfigurationSection("raids")) for (String k : y.getConfigurationSection("raids").getKeys(false))
            raids.put(UUID.fromString(k), new ArrayList<String>(y.getStringList("raids." + k)));
        if (y.isConfigurationSection("trust")) for (String k : y.getConfigurationSection("trust").getKeys(false)) {
            Set<UUID> set = new HashSet<UUID>();
            for (String s : y.getStringList("trust." + k)) set.add(UUID.fromString(s));
            trust.put(UUID.fromString(k), set);
        }
        dormant.addAll(y.getStringList("dormant"));
        for (String s : y.getStringList("placed")) {
            String[] a = s.split(";"); // chunk;x,y,z;uuid
            if (!placed.containsKey(a[0])) placed.put(a[0], new HashMap<String, UUID>());
            placed.get(a[0]).put(a[1], UUID.fromString(a[2]));
        }
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        List<String> sus = new ArrayList<String>(), blocks = new ArrayList<String>();
        for (UUID id : suspicious) sus.add(id.toString());
        y.set("suspicious", sus);
        for (Map.Entry<UUID, List<String>> e : raids.entrySet()) y.set("raids." + e.getKey(), e.getValue());
        for (Map.Entry<UUID, Set<UUID>> e : trust.entrySet()) {
            List<String> l = new ArrayList<String>();
            for (UUID id : e.getValue()) l.add(id.toString());
            y.set("trust." + e.getKey(), l);
        }
        for (Map.Entry<String, Map<String, UUID>> c : placed.entrySet())
            for (Map.Entry<String, UUID> b : c.getValue().entrySet()) blocks.add(c.getKey() + ";" + b.getKey() + ";" + b.getValue());
        y.set("placed", blocks);
        y.set("dormant", new ArrayList<String>(dormant));
        try { y.save(new File(getDataFolder(), "data.yml")); } catch (Exception ex) { getLogger().warning("Save failed: " + ex); }
    }
}
