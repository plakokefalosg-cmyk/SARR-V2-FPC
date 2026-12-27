package sarr;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.potion.PotionEffect;
import org.bukkit.util.Vector;
import java.util.*;

class Checks implements Listener, CommandExecutor {
    private final SarrFPC main;
    private final Map<String, long[]> rates = new HashMap<String, long[]>(); // start, count
    private final Map<UUID, Integer> water = new HashMap<UUID, Integer>();
    private final Map<UUID, Long> mining = new HashMap<UUID, Long>();
    private final Set<UUID> frozen = new HashSet<UUID>();

    Checks(SarrFPC main) { this.main = main; }

    boolean over(Player p, String type, int max, long ms) {
        String k = p.getUniqueId() + type;
        long now = System.currentTimeMillis();
        long[] r = rates.get(k);
        if (r == null || now - r[0] > ms) rates.put(k, r = new long[]{now, 0});
        return ++r[1] > max;
    }

    boolean skip(Player p) { return p.hasPermission("sarr.bypass") || p.getGameMode() == GameMode.CREATIVE; }

    @EventHandler(ignoreCancelled = true) public void onMove(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        Location from = e.getFrom(), to = e.getTo();
        if (frozen.contains(p.getUniqueId())) {
            if (from.distanceSquared(to) > 0) e.setTo(from);
            return;
        }
        if (!main.on("movement") || skip(p) || p.getGameMode().name().equals("SPECTATOR") || p.getAllowFlight() || p.isInsideVehicle()
                || main.is(p, "isGliding") || main.is(p, "isRiptiding") || main.exempted(p)) return;
        for (PotionEffect f : p.getActivePotionEffects())
            if (f.getType().getName().contains("JUMP") || f.getType().getName().equals("LEVITATION")) return;
        if (over(p, "timer", main.getConfig().getInt("max-timer"), 3000)) { main.flag(p, "timer"); e.setTo(from); return; }
        double dy = to.getY() - from.getY();
        String feet = to.getBlock().getType().name(), under = to.clone().add(0, -0.1, 0).getBlock().getType().name();
        if (dy > 0.9 && !feet.contains("WATER") && !feet.contains("BUBBLE") && !under.contains("SLIME") && !under.contains("BED")) {
            main.flag(p, "step"); e.setTo(from); return;
        }
        if (dy < -0.5 && p.isOnGround() && !main.nearGround(to) && over(p, "nofall", 3, 5000)) main.flag(p, "nofall");
        boolean onWater = under.contains("WATER") && feet.endsWith("AIR") && Math.abs(dy) < 0.01;
        int n = onWater && water.containsKey(p.getUniqueId()) ? water.get(p.getUniqueId()) + 1 : onWater ? 1 : 0;
        water.put(p.getUniqueId(), n);
        if (n > 20) { main.flag(p, "water walk"); e.setTo(from); }
    }

    @EventHandler public void onDamageBlock(BlockDamageEvent e) { mining.put(e.getPlayer().getUniqueId(), System.currentTimeMillis()); }

    @EventHandler public void onSwing(PlayerAnimationEvent e) {
        Player p = e.getPlayer();
        Long m = mining.get(p.getUniqueId());
        if (!main.on("combat") || skip(p) || (m != null && System.currentTimeMillis() - m < 1500)) return;
        if (over(p, "cps", main.getConfig().getInt("max-cps"), 1000)) main.flag(p, "autoclicker");
    }

    @EventHandler(ignoreCancelled = true) public void onHit(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player) || e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        Player a = (Player) e.getDamager();
        if (frozen.contains(a.getUniqueId())) { e.setCancelled(true); return; }
        if (!main.on("combat") || skip(a)) return;
        Vector look = a.getLocation().getDirection().setY(0);
        Vector aim = e.getEntity().getLocation().toVector().subtract(a.getLocation().toVector()).setY(0);
        boolean behind = aim.length() > 1.5 && look.length() > 0.1 && look.angle(aim) > 1.4;
        if (behind || over(a, "multi", 3, 100)) { e.setCancelled(true); main.flag(a, "killaura"); }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true) public void onBreak(BlockBreakEvent e) {
        Player p = e.getPlayer();
        if (frozen.contains(p.getUniqueId())) { e.setCancelled(true); return; }
        if (!main.on("blocks") || skip(p)) return;
        if (p.getEyeLocation().distance(e.getBlock().getLocation().add(0.5, 0.5, 0.5)) > 7 || over(p, "nuker", main.getConfig().getInt("max-breaks"), 1000)) {
            e.setCancelled(true); main.flag(p, "nuker");
            return;
        }
        String n = e.getBlock().getType().name();
        if ((n.contains("DIAMOND_ORE") || n.equals("ANCIENT_DEBRIS")) && over(p, "ore", main.getConfig().getInt("ore-alert"), 600000) && !over(p, "orenote", 1, 60000))
            main.alert(p.getName() + " mined many rare ores in 10 minutes, check for x-ray");
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true) public void onPlace(BlockPlaceEvent e) {
        Player p = e.getPlayer();
        if (frozen.contains(p.getUniqueId())) e.setCancelled(true);
        else if (main.on("blocks") && !skip(p) && over(p, "place", main.getConfig().getInt("max-places"), 1000)) { e.setCancelled(true); main.flag(p, "fast place"); }
    }

    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (a.length != 1) return false;
        Player t = Bukkit.getPlayer(a[0]);
        if (t == null) { s.sendMessage("[SARR] Player not online"); return true; }
        if (c.getName().equals("freeze")) {
            boolean on = frozen.add(t.getUniqueId());
            if (!on) frozen.remove(t.getUniqueId());
            s.sendMessage("[SARR] " + t.getName() + (on ? " frozen" : " unfrozen"));
            t.sendMessage("[SARR] You were " + (on ? "frozen by staff" : "unfrozen"));
        } else {
            List<String> h = main.history.get(t.getUniqueId());
            s.sendMessage("[SARR] " + t.getName() + ": " + (h == null ? "no flags" : h.toString()));
        }
        return true;
    }
}
