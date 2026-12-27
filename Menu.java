package sarr;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

class Menu implements Listener, CommandExecutor {
    // title, icon, then settings ("key|step" for numbers, "!size" spawns a stash)
    private static final String[][] PAGES = {
        {"Movement", "FEATHER", "module.movement", "max-speed|0.1", "max-timer|5", "kick-violations|1"},
        {"Combat", "IRON_SWORD", "module.combat", "max-reach|0.1", "max-cps|1", "max-crystal-rate|1", "module.pop"},
        {"Blocks and bases", "CHEST", "module.blocks", "module.base-hiding", "module.anti-xray", "ore-reveal-distance|1", "module.deepslate", "module.storage-limit",
            "dig-down-depth|1", "base-radius|1", "storage-chunks|1", "max-breaks|5", "max-places|1", "ore-alert|5"},
        {"Chat and clients", "BOOK", "module.chat", "chat-cooldown-ms|250", "blocked-words", "module.clients",
            "client-signatures", "kick-on-signature"},
        {"Protection", "IRON_BLOCK", "module.antibot", "join-limit|1", "module.antiddos", "ip-connect-limit|1",
            "module.ip-limit", "max-per-ip|1", "ip-exempt", "attack-threshold|5"},
        {"Anti-lag", "HOPPER", "module.antilag", "item-clear-minutes|1", "mob-cap|5", "redstone-limit|50", "tnt-limit|5"},
        {"Shared bans", "ANVIL", "module.shared-bans", "module.share-ban"},
        {"Stashes", "ENDER_CHEST", "module.stash", "stash-minutes|1", "!small", "!medium", "!big"},
        {"Wurst counters", "DIAMOND_SWORD", "afk-minutes|1", "wurst.anti-afk", "wurst.auto-fish", "wurst.anti-knockback", "wurst.no-slow", "wurst.no-web", "wurst.fast-ladder", "wurst.criticals", "wurst.boat-fly", "wurst.glide", "wurst.high-jump", "wurst.no-clip", "wurst.derp", "wurst.fast-eat", "wurst.fast-bow", "wurst.command-spam", "wurst.right-click-aura"}};

    static class Page implements InventoryHolder {
        final int id; Inventory inv;
        Page(int id) { this.id = id; }
        public Inventory getInventory() { return inv; }
    }

    private final SarrFPC main;
    private final Map<UUID, String> typing = new ConcurrentHashMap<UUID, String>();

    Menu(SarrFPC main) { this.main = main; }

    private ItemStack icon(String material, String name, String... lore) {
        ItemStack item = new ItemStack(Material.matchMaterial(material));
        ItemMeta m = item.getItemMeta();
        m.setDisplayName(ChatColor.AQUA + name);
        m.setLore(Arrays.asList(lore));
        item.setItemMeta(m);
        return item;
    }

    private void draw(Page page) {
        if (page.id < 0) {
            for (int i = 0; i < PAGES.length; i++)
                page.inv.setItem(9 + i, icon(PAGES[i][1], PAGES[i][0], ChatColor.GRAY + "Click to open"));
            return;
        }
        String[] row = PAGES[page.id];
        for (int i = 2; i < row.length; i++) {
            if (row[i].startsWith("!")) {
                page.inv.setItem(i - 2, icon("CHEST", "Spawn " + row[i].substring(1) + " stash", "Builds where you stand"));
                continue;
            }
            String key = row[i].split("\\|")[0], name = key.replace("module.", "").replace("wurst.", "").replace('-', ' ');
            Object v = main.getConfig().get(key);
            if (v instanceof Boolean)
                page.inv.setItem(i - 2, icon((Boolean) v ? "EMERALD_BLOCK" : "REDSTONE_BLOCK", name,
                        (Boolean) v ? ChatColor.GREEN + "ON" : ChatColor.RED + "OFF", "Click to switch"));
            else if (v instanceof Number)
                page.inv.setItem(i - 2, icon("PAPER", name, ChatColor.WHITE + "" + v, "Left click: more", "Right click: less"));
            else page.inv.setItem(i - 2, icon("BOOK", name, ChatColor.WHITE + "" + v, "Click, then type in chat"));
        }
        page.inv.setItem(26, icon("ARROW", "Back"));
    }

    private void open(Player p, int id) {
        Page page = new Page(id);
        page.inv = Bukkit.createInventory(page, 27, id < 0 ? "SARR F.P.C" : "SARR - " + PAGES[id][0]);
        draw(page);
        p.openInventory(page.inv);
    }

    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (s instanceof Player) open((Player) s, -1);
        return s instanceof Player;
    }

    @EventHandler public void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof Page) e.setCancelled(true);
    }

    @EventHandler public void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof Page)) return;
        e.setCancelled(true);
        final Page page = (Page) e.getInventory().getHolder();
        final Player p = (Player) e.getWhoClicked();
        final int slot = e.getRawSlot();
        final boolean right = e.isRightClick();
        if (!p.hasPermission("sarr.admin") || slot < 0 || slot > 26) return;
        // act next tick: opening or closing menus inside a click event is unsafe
        Bukkit.getScheduler().runTask(main, new Runnable() { public void run() { click(p, page, slot, right); }});
    }

    private void click(Player p, Page page, int slot, boolean right) {
        if (page.id < 0) {
            if (slot >= 9 && slot - 9 < PAGES.length) open(p, slot - 9);
            return;
        }
        if (slot == 26) { open(p, -1); return; }
        String[] row = PAGES[page.id];
        if (slot + 2 >= row.length) return;
        if (row[slot + 2].startsWith("!")) {
            p.closeInventory();
            p.performCommand("sarr-fpc:spawn stash " + row[slot + 2].substring(1));
            return;
        }
        String[] part = row[slot + 2].split("\\|");
        Object v = main.getConfig().get(part[0]);
        if (v instanceof Boolean) main.getConfig().set(part[0], !(Boolean) v);
        else if (v instanceof Number) {
            double step = Double.parseDouble(part[1]);
            double n = Math.max(step, ((Number) v).doubleValue() + (right ? -step : step));
            if (step < 1) main.getConfig().set(part[0], Math.round(n * 10) / 10.0);
            else main.getConfig().set(part[0], (int) n);
        } else {
            typing.put(p.getUniqueId(), part[0]);
            p.closeInventory();
            p.sendMessage("[SARR] Type a word to add, -word to remove, or cancel");
            return;
        }
        main.saveConfig();
        main.apply();
        draw(page);
    }

    @EventHandler(priority = EventPriority.LOWEST) public void onType(final AsyncPlayerChatEvent e) {
        final String key = typing.remove(e.getPlayer().getUniqueId());
        if (key == null) return;
        e.setCancelled(true);
        Bukkit.getScheduler().runTask(main, new Runnable() { public void run() {
            String word = e.getMessage().trim();
            if (word.equalsIgnoreCase("cancel")) return;
            List<String> list = new ArrayList<String>(main.getConfig().getStringList(key));
            if (word.startsWith("-")) list.remove(word.substring(1)); else list.add(word);
            main.getConfig().set(key, list);
            main.saveConfig();
            e.getPlayer().sendMessage("[SARR] " + key + ": " + list);
        }});
    }
}
