package sarr;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import java.io.File;
import java.net.InetAddress;
import java.util.*;

/** Shares normal bans, throttles connection floods and runs /pop. */
class Guard implements Listener, CommandExecutor {
    private final SarrFPC main;
    private final Extras extras;
    private final Map<String, Integer> perIp = new HashMap<String, Integer>();
    private long window, lockUntil;
    private int total;

    Guard(SarrFPC main, Extras extras) { this.main = main; this.extras = extras; }

    // ---------- normal /ban and /pardon ----------
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerCommand(PlayerCommandPreprocessEvent e) { watch(e.getMessage().substring(1)); }
    @EventHandler(priority = EventPriority.MONITOR)
    public void onConsole(ServerCommandEvent e) { watch(e.getCommand()); }

    @SuppressWarnings("deprecation")
    private void watch(String line) {
        final String[] a = line.trim().split(" +");
        if (a.length < 2 || !main.on("shared-bans") || !main.on("share-ban")) return;
        String cmd = a[0].toLowerCase(Locale.ROOT);
        cmd = cmd.substring(cmd.indexOf(':') + 1);
        final boolean ban = cmd.equals("ban"), pardon = cmd.equals("pardon") || cmd.equals("unban");
        if (!ban && !pardon) return;
        final String name = a[1].replace("/", "");
        final boolean was = Bukkit.getOfflinePlayer(name).isBanned();
        final String reason = a.length > 2 ? String.join(" ", Arrays.copyOfRange(a, 2, a.length)) : "banned";
        // one tick later: only act if the command really changed the ban, so no-permission attempts do nothing
        Bukkit.getScheduler().runTaskLater(main, new Runnable() { public void run() {
            OfflinePlayer t = Bukkit.getOfflinePlayer(name);
            if (ban && !was && t.isBanned()) extras.share(t.getUniqueId(), reason);
            if (pardon && was && !t.isBanned()) extras.share(t.getUniqueId(), null);
        }}, 1L);
    }

    // ---------- connection floods ----------
    @EventHandler public synchronized void onPreLogin(AsyncPlayerPreLoginEvent e) {
        if (!main.on("antiddos")) return;
        long now = System.currentTimeMillis();
        if (now - window > 10000) { window = now; total = 0; perIp.clear(); }
        String ip = e.getAddress().getHostAddress();
        int n = perIp.containsKey(ip) ? perIp.get(ip) + 1 : 1;
        perIp.put(ip, n);
        if (++total > main.getConfig().getInt("attack-threshold")) lockUntil = now + 60000;
        if (n > main.getConfig().getInt("ip-connect-limit")
                || (now < lockUntil && !Bukkit.getOfflinePlayer(e.getUniqueId()).hasPlayedBefore()))
            e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, "[SARR] Connection limited, try again shortly");
    }

    // ---------- accounts per IP (all accounts ever seen, not only online ones) ----------
    private File file() { return new File(main.getDataFolder(), "ips.yml"); }
    private static String key(InetAddress a) { return a.getHostAddress().replace('.', '_').replace(':', '_'); }

    private boolean excepted(Player p, InetAddress a) {
        for (String x : main.getConfig().getStringList("ip-exempt"))
            if (x.equalsIgnoreCase(p.getName()) || x.equals(a.getHostAddress())) return true;
        return false;
    }

    @EventHandler(priority = EventPriority.HIGH) public void onLogin(PlayerLoginEvent e) {
        if (!main.on("ip-limit") || e.getResult() != PlayerLoginEvent.Result.ALLOWED
                || excepted(e.getPlayer(), e.getAddress())) return;
        List<String> ids = YamlConfiguration.loadConfiguration(file()).getStringList(key(e.getAddress()));
        if (!ids.contains(e.getPlayer().getUniqueId().toString()) && ids.size() >= main.getConfig().getInt("max-per-ip"))
            e.disallow(PlayerLoginEvent.Result.KICK_OTHER, "[SARR] Account limit reached for your connection. Ask staff for an exception.");
    }

    @EventHandler public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (!main.on("ip-limit") || p.getAddress() == null || excepted(p, p.getAddress().getAddress())) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file());
        List<String> ids = y.getStringList(key(p.getAddress().getAddress()));
        if (ids.contains(p.getUniqueId().toString())) return;
        ids.add(p.getUniqueId().toString());
        y.set(key(p.getAddress().getAddress()), ids);
        try { y.save(file()); } catch (Exception ex) { main.getLogger().warning("Could not save ips.yml: " + ex); }
    }

    // ---------- /pop ----------
    private boolean totem(ItemStack i) { return i != null && i.getType().name().contains("TOTEM"); }

    @SuppressWarnings("deprecation")
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (a.length != 1) return false;
        Player t = Bukkit.getPlayer(a[0]);
        if (!main.on("pop") || t == null) { s.sendMessage("[SARR] Player offline or /pop is turned off"); return true; }
        ItemStack off = null;
        try { off = (ItemStack) PlayerInventory.class.getMethod("getItemInOffHand").invoke(t.getInventory()); }
        catch (Exception ignored) { }
        String mode = t.getGameMode().name();
        if (!(totem(off) || totem(t.getItemInHand())) || mode.equals("CREATIVE") || mode.equals("SPECTATOR")) {
            s.sendMessage("[SARR] They need to be in survival and holding a totem");
            return true; // never damage someone who has no totem
        }
        ItemStack[] armor = t.getInventory().getArmorContents();
        t.getInventory().setArmorContents(new ItemStack[4]); // so the hit does not wear it out
        try { t.setNoDamageTicks(0); t.damage(1000.0); }
        finally { t.getInventory().setArmorContents(armor); }
        s.sendMessage("[SARR] Popped " + t.getName());
        return true;
    }
}
