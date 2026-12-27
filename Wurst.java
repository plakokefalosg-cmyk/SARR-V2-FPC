package sarr;

import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.*;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.potion.PotionEffect;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Counters for Wurst-style hacks that a server can see. */
class Wurst implements Listener {
    private final SarrFPC main;
    private final Checks checks;
    private final Map<UUID, Long> active = new ConcurrentHashMap<UUID, Long>();
    private final Map<String, Long> last = new HashMap<String, Long>();
    private final Map<UUID, Double> groundY = new HashMap<UUID, Double>();
    private final Map<UUID, Integer> gliding = new HashMap<UUID, Integer>(), boating = new HashMap<UUID, Integer>();

    Wurst(final SarrFPC main, Checks checks) {
        this.main = main;
        this.checks = checks;
        Bukkit.getScheduler().runTaskTimer(main, new Runnable() { public void run() { kickIdle(); }}, 600L, 600L);
    }

    private boolean on(Player p, String check) {
        return main.getConfig().getBoolean("wurst." + check) && !checks.skip(p) && !p.getGameMode().name().equals("SPECTATOR");
    }

    private long since(Player p, String type) {
        Long before = last.put(p.getUniqueId() + type, System.currentTimeMillis());
        return before == null ? Long.MAX_VALUE : System.currentTimeMillis() - before;
    }

    // ---------- anti-AFK: walking or looking around does not count as activity ----------
    private void awake(Player p) { active.put(p.getUniqueId(), System.currentTimeMillis()); }

    private void kickIdle() {
        long limit = main.getConfig().getInt("afk-minutes") * 60000L;
        for (Player p : Bukkit.getOnlinePlayers()) {
            Long a = active.get(p.getUniqueId());
            if (a == null) awake(p);
            else if (on(p, "anti-afk") && !p.hasPermission("sarr.staff") && System.currentTimeMillis() - a > limit)
                p.kickPlayer("SARR FPC: AFK");
        }
    }

    @EventHandler public void onJoin(PlayerJoinEvent e) { awake(e.getPlayer()); }
    @EventHandler public void onChat(AsyncPlayerChatEvent e) { awake(e.getPlayer()); }
    @EventHandler public void onBreak(BlockBreakEvent e) { awake(e.getPlayer()); }
    @EventHandler public void onPlace(BlockPlaceEvent e) { awake(e.getPlayer()); }
    @EventHandler public void onInventory(InventoryClickEvent e) { if (e.getWhoClicked() instanceof Player) awake((Player) e.getWhoClicked()); }

    @EventHandler public void onCommand(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        awake(p);
        if (on(p, "command-spam") && !p.hasPermission("sarr.staff") && checks.over(p, "cmd", 5, 3000)) e.setCancelled(true);
    }

    @EventHandler public void onUse(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        awake(p);
        if (e.getAction().name().startsWith("RIGHT") && on(p, "right-click-aura") && checks.over(p, "use", 20, 1000)) {
            e.setCancelled(true); main.flag(p, "right-click aura");
        }
    }

    // ---------- movement ----------
    @EventHandler(ignoreCancelled = true) public void onMove(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        UUID id = p.getUniqueId();
        Location from = e.getFrom(), to = e.getTo();
        if (on(p, "derp") && Math.abs(to.getPitch()) > 90.1) main.flag(p, "derp");
        if (p.getAllowFlight() || p.isInsideVehicle() || main.exempted(p)
                || main.is(p, "isGliding") || main.is(p, "isRiptiding")) { groundY.remove(id); return; }
        boolean boosted = false;
        for (PotionEffect f : p.getActivePotionEffects()) {
            String n = f.getType().getName();
            boosted |= n.contains("JUMP") || n.equals("LEVITATION") || n.contains("SLOW_FALL");
        }
        double dx = to.getX() - from.getX(), dy = to.getY() - from.getY(), dz = to.getZ() - from.getZ();
        double flat = Math.sqrt(dx * dx + dz * dz);
        String feet = to.getBlock().getType().name(), was = from.getBlock().getType().name();

        if (on(p, "no-clip") && to.clone().add(0, 1.5, 0).getBlock().getType().isOccluding()
                && !from.clone().add(0, 1.5, 0).getBlock().getType().isOccluding()) stop(e, "noclip");
        if (on(p, "no-web") && feet.contains("WEB") && was.contains("WEB") && flat > 0.15 && checks.over(p, "web", 5, 3000)) stop(e, "no web");
        if (on(p, "fast-ladder") && dy > 0.17 && (feet.equals("LADDER") || feet.equals("VINE")) && was.equals(feet)
                && checks.over(p, "ladder", 5, 3000)) stop(e, "fast ladder");
        if (on(p, "no-slow") && p.isBlocking() && flat > 0.3 && checks.over(p, "slow", 10, 3000)) stop(e, "no slow");

        boolean ground = main.nearGround(to);
        if (ground) {
            String under = to.clone().add(0, -0.5, 0).getBlock().getType().name();
            if (under.contains("SLIME") || under.contains("BED")) groundY.remove(id); // bounces are fine
            else groundY.put(id, to.getY());
        } else if (on(p, "high-jump") && !boosted && groundY.containsKey(id) && to.getY() - groundY.get(id) > 2) stop(e, "high jump");

        boolean floaty = !ground && !boosted && dy < 0 && dy > -0.12 && feet.endsWith("AIR");
        int n = floaty && gliding.containsKey(id) ? gliding.get(id) + 1 : floaty ? 1 : 0;
        gliding.put(id, n);
        if (n > 25 && on(p, "glide")) stop(e, "glide");
    }

    private void stop(PlayerMoveEvent e, String why) { e.setTo(e.getFrom()); main.flag(e.getPlayer(), why); }

    @EventHandler public void onBoat(VehicleMoveEvent e) {
        if (!(e.getVehicle() instanceof Boat) || !(e.getVehicle().getPassenger() instanceof Player)) return;
        Player p = (Player) e.getVehicle().getPassenger();
        boolean flying = e.getTo().getY() >= e.getFrom().getY() && !main.nearGround(e.getTo());
        int n = flying && boating.containsKey(p.getUniqueId()) ? boating.get(p.getUniqueId()) + 1 : flying ? 1 : 0;
        boating.put(p.getUniqueId(), n);
        if (n > 30 && on(p, "boat-fly")) { e.getVehicle().eject(); boating.remove(p.getUniqueId()); main.flag(p, "boat fly"); }
    }

    @EventHandler(ignoreCancelled = true) public void onKnock(PlayerVelocityEvent e) {
        final Player p = e.getPlayer();
        double x = e.getVelocity().getX(), z = e.getVelocity().getZ();
        if (!on(p, "anti-knockback") || x * x + z * z < 0.09) return;
        final Location start = p.getLocation();
        Bukkit.getScheduler().runTaskLater(main, new Runnable() { public void run() {
            Location now = p.getLocation();
            String in = now.getBlock().getType().name();
            if (p.isOnline() && !p.isDead() && now.getWorld().equals(start.getWorld()) && now.distance(start) < 0.1
                    && !in.contains("WEB") && !in.contains("WATER") && checks.over(p, "akb", 2, 30000)) main.flag(p, "anti-knockback");
        }}, 10L);
    }

    // ---------- actions ----------
    @EventHandler(ignoreCancelled = true) public void onHit(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player) || e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        Player a = (Player) e.getDamager();
        awake(a);
        if (on(a, "criticals") && a.getFallDistance() > 0 && a.getFallDistance() < 0.2
                && a.getLocation().add(0, -0.1, 0).getBlock().getType().isSolid() && checks.over(a, "crit", 4, 10000))
            main.flag(a, "criticals");
    }

    @EventHandler public void onFish(PlayerFishEvent e) {
        Player p = e.getPlayer();
        String state = e.getState().name();
        if (state.equals("CAUGHT_FISH")) since(p, "caught");
        else if (state.equals("FISHING") && since(p, "caught") < 200 && on(p, "auto-fish") && checks.over(p, "fish", 5, 300000))
            main.flag(p, "auto fish");
    }

    @EventHandler(ignoreCancelled = true) public void onEat(PlayerItemConsumeEvent e) {
        Player p = e.getPlayer();
        if (since(p, "eat") < 1000 && on(p, "fast-eat")) { e.setCancelled(true); main.flag(p, "fast eat"); }
    }

    @EventHandler(ignoreCancelled = true) public void onBow(EntityShootBowEvent e) {
        if (!(e.getEntity() instanceof Player) || e.getBow() == null || e.getBow().getType().name().contains("CROSSBOW")) return;
        Player p = (Player) e.getEntity();
        if (e.getForce() > 0.99 && since(p, "bow") < 700 && on(p, "fast-bow")) { e.setCancelled(true); main.flag(p, "fast bow"); }
    }
}
