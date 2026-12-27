package sarr;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.*;
import org.bukkit.plugin.EventExecutor;
import java.sql.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Shared cheat bans, TikTok-style cheat checks, bot protection and anti-lag. */
class Extras implements Listener, CommandExecutor {
    private final SarrFPC main;
    private final Checks checks;
    private final Map<UUID, Long> popped = new HashMap<UUID, Long>();
    private final Set<UUID> still = Collections.newSetFromMap(new ConcurrentHashMap<UUID, Boolean>());
    private final Map<String, Integer> chunkLoad = new HashMap<String, Integer>();
    private long joinWindow;
    private int joins, seconds;

    Extras(SarrFPC main, Checks checks) {
        this.main = main;
        this.checks = checks;
        try { // totems only exist on 1.11+
            Class<? extends Event> type = Class.forName("org.bukkit.event.entity.EntityResurrectEvent").asSubclass(Event.class);
            Bukkit.getPluginManager().registerEvent(type, this, EventPriority.MONITOR, new EventExecutor() {
                public void execute(Listener l, Event e) {
                    if (e instanceof EntityEvent && !((Cancellable) e).isCancelled())
                        popped.put(((EntityEvent) e).getEntity().getUniqueId(), System.currentTimeMillis());
                }
            }, main);
        } catch (ClassNotFoundException ignored) { }
        Bukkit.getScheduler().runTaskTimer(main, new Runnable() { public void run() { tick(); }}, 20L, 20L);
    }

    // ---------- anti-lag ----------
    private void tick() {
        chunkLoad.clear();
        if (!main.on("antilag")) return;
        int every = Math.max(1, main.getConfig().getInt("item-clear-minutes")) * 60;
        seconds++;
        if (seconds == every - 30) Bukkit.broadcastMessage("[SARR] Old dropped items are cleared in 30 seconds");
        if (seconds < every) return;
        seconds = 0;
        for (World w : Bukkit.getWorlds())
            for (Item i : w.getEntitiesByClass(Item.class)) if (i.getTicksLived() > 2400) i.remove();
    }

    private boolean busy(Chunk c, String type, int limit) {
        String k = type + c.getWorld().getName() + c.getX() + "," + c.getZ();
        int n = chunkLoad.containsKey(k) ? chunkLoad.get(k) + 1 : 1;
        chunkLoad.put(k, n);
        return main.on("antilag") && n > limit;
    }

    @EventHandler public void onRedstone(BlockRedstoneEvent e) {
        if (busy(e.getBlock().getChunk(), "r", main.getConfig().getInt("redstone-limit"))) e.setNewCurrent(e.getOldCurrent());
    }

    @EventHandler(ignoreCancelled = true) public void onTnt(ExplosionPrimeEvent e) {
        if (e.getEntity() instanceof TNTPrimed && busy(e.getEntity().getLocation().getChunk(), "t", main.getConfig().getInt("tnt-limit"))) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true) public void onMob(CreatureSpawnEvent e) {
        String why = e.getSpawnReason().name();
        if (!main.on("antilag") || why.equals("CUSTOM") || why.equals("SPAWNER_EGG")) return;
        int alive = 0;
        for (Entity x : e.getLocation().getChunk().getEntities()) if (x instanceof LivingEntity) alive++;
        if (alive >= main.getConfig().getInt("mob-cap")) e.setCancelled(true);
    }

    // ---------- bots ----------
    @EventHandler public synchronized void onPreLogin(AsyncPlayerPreLoginEvent e) {
        if (!main.on("antibot") || Bukkit.getOfflinePlayer(e.getUniqueId()).hasPlayedBefore()) return;
        long now = System.currentTimeMillis();
        if (now - joinWindow > 10000) { joinWindow = now; joins = 0; }
        if (++joins > main.getConfig().getInt("join-limit"))
            e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, "[SARR] Too many new joins, try again shortly");
    }

    @EventHandler public void onMove(PlayerMoveEvent e) { still.remove(e.getPlayer().getUniqueId()); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true) public void onChat(AsyncPlayerChatEvent e) {
        if (main.on("antibot") && still.contains(e.getPlayer().getUniqueId())) {
            e.setCancelled(true);
            e.getPlayer().sendMessage("[SARR] Move before chatting");
        }
    }

    // ---------- TikTok-style cheats ----------
    @EventHandler(ignoreCancelled = true) public void onCrystal(EntityDamageByEntityEvent e) {
        if (!main.on("combat") || !(e.getDamager() instanceof Player) || !e.getEntityType().name().contains("CRYSTAL")) return;
        Player p = (Player) e.getDamager();
        if (!checks.skip(p) && checks.over(p, "crystal", main.getConfig().getInt("max-crystal-rate"), 1000)) { e.setCancelled(true); main.flag(p, "crystal macro"); }
    }

    @EventHandler(ignoreCancelled = true) public void onClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player) || e.getInventory().getHolder() instanceof Menu.Page) return;
        Player p = (Player) e.getWhoClicked();
        if (checks.skip(p)) return;
        Long pop = popped.get(p.getUniqueId());
        boolean totem = (e.getCurrentItem() != null && e.getCurrentItem().getType().name().contains("TOTEM"))
                || (e.getCursor() != null && e.getCursor().getType().name().contains("TOTEM"));
        if (main.on("combat") && totem && pop != null && System.currentTimeMillis() - pop < 150) main.flag(p, "auto totem");
        if (main.on("blocks") && e.isShiftClick() && checks.over(p, "steal", 20, 1000)) { e.setCancelled(true); main.flag(p, "chest stealer"); }
    }

    @EventHandler(ignoreCancelled = true) public void onBridge(BlockPlaceEvent e) {
        Player p = e.getPlayer();
        Block b = e.getBlock();
        Location l = p.getLocation();
        if (main.on("blocks") && !checks.skip(p) && b.getY() == l.getBlockY() - 1 && e.getBlockAgainst().getY() == b.getY()
                && l.getPitch() < 30 && checks.over(p, "scaffold", 3, 3000)) { e.setCancelled(true); main.flag(p, "scaffold"); }
    }

    // ---------- shared cheat bans ----------
    private Connection db() throws SQLException {
        String url = main.getConfig().getString("ban-db-url");
        if (url == null || url.isEmpty()) throw new SQLException("ban-db-url is not set in config.yml");
        Connection c = DriverManager.getConnection(url, main.getConfig().getString("ban-db-user"), main.getConfig().getString("ban-db-password"));
        Statement s = c.createStatement();
        s.execute("CREATE TABLE IF NOT EXISTS sarr_bans (uuid VARCHAR(36) PRIMARY KEY, reason VARCHAR(200))");
        s.close();
        return c;
    }

    @EventHandler public void onJoin(PlayerJoinEvent e) {
        final Player p = e.getPlayer();
        still.add(p.getUniqueId());
        if (!main.on("shared-bans") || main.getConfig().getString("ban-db-url").isEmpty()) return;
        Bukkit.getScheduler().runTaskAsynchronously(main, new Runnable() { public void run() {
            try {
                Connection c = db();
                try {
                    PreparedStatement q = c.prepareStatement("SELECT reason FROM sarr_bans WHERE uuid = ?");
                    q.setString(1, p.getUniqueId().toString());
                    ResultSet r = q.executeQuery();
                    if (!r.next()) return;
                    final String reason = r.getString(1);
                    Bukkit.getScheduler().runTask(main, new Runnable() { public void run() {
                        main.markSuspicious(p, "banned on a SARR server: " + reason);
                    }});
                } finally { c.close(); }
            } catch (SQLException ex) { main.getLogger().warning("Ban database: " + ex.getMessage()); }
        }});
    }

    @SuppressWarnings("deprecation")
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (a.length < 1) return false;
        final OfflinePlayer target = Bukkit.getOfflinePlayer(a[0]);
        final String reason = a.length > 1 ? String.join(" ", Arrays.copyOfRange(a, 1, a.length)) : "cheating";
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "ban " + a[0] + " " + reason);
        share(target.getUniqueId(), reason);
        s.sendMessage("[SARR] Cheat-banned " + a[0]);
        return true;
    }

    /** Adds a ban to the shared list, or removes it when reason is null. */
    void share(final UUID id, final String reason) {
        if (!main.on("shared-bans") || main.getConfig().getString("ban-db-url").isEmpty()) return;
        Bukkit.getScheduler().runTaskAsynchronously(main, new Runnable() { public void run() {
            try {
                Connection c = db();
                try {
                    PreparedStatement q = c.prepareStatement(reason == null
                            ? "DELETE FROM sarr_bans WHERE uuid = ?" : "REPLACE INTO sarr_bans (uuid, reason) VALUES (?, ?)");
                    q.setString(1, id.toString());
                    if (reason != null) q.setString(2, reason.length() > 200 ? reason.substring(0, 200) : reason);
                    q.executeUpdate();
                } finally { c.close(); }
            } catch (SQLException ex) { main.getLogger().warning("Ban not shared: " + ex.getMessage()); }
        }});
    }
}
