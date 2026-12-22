package me.coinhunt;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.io.File;
import java.io.IOException;
import java.util.*;

public class CoinHunt extends JavaPlugin implements Listener {
    private static final List<String> TIERS = List.of("beginner", "intermediate", "elite");
    private NamespacedKey coinKey, trackerKey, villagerKey;
    private File dataFile;
    private YamlConfiguration data;
    private final Map<UUID, UUID> tracking = new HashMap<>();

    /** Marks our menus so clicks can be recognised. */
    private static class Menu implements InventoryHolder {
        final String type;
        final int page;
        Inventory inv;
        Menu(String type, int page, String title) {
            this.type = type;
            this.page = page;
            this.inv = Bukkit.createInventory(this, 54, Component.text(title));
        }
        @Override public Inventory getInventory() { return inv; }
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        coinKey = new NamespacedKey(this, "coin");
        trackerKey = new NamespacedKey(this, "tracker");
        villagerKey = new NamespacedKey(this, "villager");
        dataFile = new File(getDataFolder(), "data.yml");
        data = YamlConfiguration.loadConfiguration(dataFile);
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::tick, 20L, 10L);
    }

    @Override
    public void onDisable() { save(); }

    private void save() {
        try { data.save(dataFile); }
        catch (IOException e) { getLogger().severe("Could not save data.yml: " + e.getMessage()); }
    }

    // ---------- balances and glowing ----------
    private int balance(UUID id) {
        return data.getInt("balance." + id, getConfig().getInt("start-balance"));
    }

    private void addBalance(UUID id, int amount) {
        int now = balance(id) + amount;
        data.set("balance." + id, now);
        if (now <= getConfig().getInt("glow-at")) data.set("glow." + id, true);
        save();
    }

    private void tick() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            // Re-applied so milk and death do not remove it
            if (data.getBoolean("glow." + p.getUniqueId())) {
                p.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING,
                        PotionEffect.INFINITE_DURATION, 0, false, false));
            }
            UUID targetId = tracking.get(p.getUniqueId());
            if (targetId == null || !isTracker(p.getInventory().getItemInMainHand())) continue;
            Player t = Bukkit.getPlayer(targetId);
            String text;
            if (t == null) text = "Target is offline";
            else if (!t.getWorld().equals(p.getWorld())) text = t.getName() + " is in another dimension";
            else text = t.getName() + ": " + (int) p.getLocation().distance(t.getLocation()) + " blocks";
            p.sendActionBar(Component.text(text, NamedTextColor.GOLD));
        }
    }

    // ---------- items ----------
    private static Component plain(String s, NamedTextColor c) {
        return Component.text(s, c).decoration(TextDecoration.ITALIC, false);
    }

    private ItemStack item(Material m, String name, String... lore) {
        ItemStack stack = new ItemStack(m);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(plain(name, NamedTextColor.GOLD));
        meta.lore(Arrays.stream(lore).map(l -> plain(l, NamedTextColor.GRAY)).toList());
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack coin(int value) {
        ItemStack stack = item(Material.PAPER, value == 1 ? "Coin" : value + " Coins",
                "Right-click to deposit", "Sneak to deposit the whole stack");
        ItemMeta meta = stack.getItemMeta();
        meta.getPersistentDataContainer().set(coinKey, PersistentDataType.INTEGER, value);
        meta.setEnchantmentGlintOverride(true);
        meta.setMaxStackSize(99); // the highest Minecraft allows
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack tracker() {
        ItemStack stack = item(Material.BRUSH, "Player Tracker", "Right-click to choose a player");
        ItemMeta meta = stack.getItemMeta();
        meta.getPersistentDataContainer().set(trackerKey, PersistentDataType.BYTE, (byte) 1);
        meta.setEnchantmentGlintOverride(true);
        stack.setItemMeta(meta);
        return stack;
    }

    private int coinValue(ItemStack s) {
        if (s == null || !s.hasItemMeta()) return 0;
        return s.getItemMeta().getPersistentDataContainer()
                .getOrDefault(coinKey, PersistentDataType.INTEGER, 0);
    }

    private boolean isTracker(ItemStack s) {
        return s != null && s.hasItemMeta()
                && s.getItemMeta().getPersistentDataContainer().has(trackerKey, PersistentDataType.BYTE);
    }

    private void give(Player p, ItemStack s) {
        p.getInventory().addItem(s).values()
                .forEach(left -> p.getWorld().dropItemNaturally(p.getLocation(), left));
    }

    // ---------- menus ----------
    private void openPlayers(Player viewer, int page) {
        List<Player> others = new ArrayList<>(Bukkit.getOnlinePlayers());
        others.remove(viewer);
        Menu menu = new Menu("players", page, "Choose a player");
        for (int i = 0; i < 45 && page * 45 + i < others.size(); i++) {
            Player t = others.get(page * 45 + i);
            ItemStack head = item(Material.PLAYER_HEAD, t.getName(), "Click to track");
            SkullMeta meta = (SkullMeta) head.getItemMeta();
            meta.setOwningPlayer(t);
            head.setItemMeta(meta);
            menu.inv.setItem(i, head);
        }
        if (page > 0) menu.inv.setItem(45, item(Material.ARROW, "Previous page"));
        if ((page + 1) * 45 < others.size()) menu.inv.setItem(53, item(Material.ARROW, "Next page"));
        viewer.openInventory(menu.inv);
    }

    private void openShop(Player p) {
        Menu menu = new Menu("shop", 0, "Tracker Shop");
        ItemStack t = tracker();
        ItemMeta meta = t.getItemMeta();
        meta.lore(List.of(plain("Price: " + getConfig().getInt("tracker-price"), NamedTextColor.YELLOW)));
        t.setItemMeta(meta);
        menu.inv.setItem(0, t);
        for (int slot = 1; slot < 54; slot++) {
            ItemStack sale = data.getItemStack("shop." + slot + ".item");
            if (sale == null) continue;
            ItemStack shown = sale.clone();
            ItemMeta m = shown.getItemMeta();
            List<Component> lore = m.lore() == null ? new ArrayList<>() : new ArrayList<>(m.lore());
            lore.add(plain("Slot " + slot + " - Price: " + data.getInt("shop." + slot + ".price"),
                    NamedTextColor.YELLOW));
            m.lore(lore);
            shown.setItemMeta(m);
            menu.inv.setItem(slot, shown);
        }
        p.openInventory(menu.inv);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Menu menu)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        int slot = e.getRawSlot();
        if (slot < 0 || slot >= 54 || e.getCurrentItem() == null) return;

        if (menu.type.equals("players")) {
            if (slot == 45) openPlayers(p, menu.page - 1);
            else if (slot == 53) openPlayers(p, menu.page + 1);
            else if (e.getCurrentItem().getItemMeta() instanceof SkullMeta skull
                    && skull.getOwningPlayer() != null) {
                tracking.put(p.getUniqueId(), skull.getOwningPlayer().getUniqueId());
                p.closeInventory();
            }
            return;
        }

        int price;
        ItemStack bought;
        if (slot == 0) {
            price = getConfig().getInt("tracker-price");
            bought = tracker();
        } else {
            ItemStack sale = data.getItemStack("shop." + slot + ".item");
            if (sale == null) return;
            price = data.getInt("shop." + slot + ".price");
            bought = sale.clone();
        }
        if (balance(p.getUniqueId()) < price) {
            p.sendMessage("You need " + price + " coins.");
            return;
        }
        addBalance(p.getUniqueId(), -price);
        give(p, bought);
        p.sendMessage("Bought for " + price + " coins.");
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Menu) e.setCancelled(true);
    }

    // ---------- events ----------
    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        if (!data.contains("balance." + id)) addBalance(id, 0);
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        Player victim = e.getEntity();
        Player killer = victim.getKiller();
        if (killer == null || killer.equals(victim)) return;

        int reward = getConfig().getInt("kill-reward");
        String path = "contract." + killer.getUniqueId();
        if (victim.getUniqueId().toString().equals(data.getString(path + ".target"))
                && System.currentTimeMillis() < data.getLong(path + ".expires")) {
            reward = getConfig().getInt("contracts." + data.getString(path + ".tier") + ".reward");
            data.set(path, null);
            killer.sendMessage("Contract complete!");
        }
        addBalance(killer.getUniqueId(), reward);
        addBalance(victim.getUniqueId(), -getConfig().getInt("death-loss"));
        killer.sendMessage("+" + reward + " coins");
    }

    @EventHandler
    public void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack held = e.getItem();
        Player p = e.getPlayer();
        if (isTracker(held)) {
            e.setCancelled(true);
            if (e.getHand() == EquipmentSlot.HAND) openPlayers(p, 0);
            return;
        }
        int value = coinValue(held);
        if (value > 0) {
            e.setCancelled(true);
            int count = p.isSneaking() ? held.getAmount() : 1;
            held.setAmount(held.getAmount() - count);
            addBalance(p.getUniqueId(), value * count);
            p.sendMessage("Deposited " + value * count + " coins.");
        }
    }

    @EventHandler
    public void onUseEntity(PlayerInteractEntityEvent e) {
        Player p = e.getPlayer();
        Entity clicked = e.getRightClicked();
        if (clicked.getPersistentDataContainer().has(villagerKey, PersistentDataType.BYTE)) {
            e.setCancelled(true);
            if (e.getHand() == EquipmentSlot.HAND) openShop(p);
        } else if (isTracker(p.getInventory().getItem(e.getHand()))) {
            e.setCancelled(true);
        }
    }

    @EventHandler
    public void onPlace(BlockPlaceEvent e) {
        if (coinValue(e.getItemInHand()) > 0) e.setCancelled(true);
    }

    @EventHandler
    public void onCraft(PrepareItemCraftEvent e) {
        for (ItemStack s : e.getInventory().getMatrix()) {
            if (coinValue(s) > 0) { e.getInventory().setResult(null); return; }
        }
    }

    // ---------- commands ----------
    private Integer number(String s) {
        try { return Integer.parseInt(s); }
        catch (NumberFormatException ex) { return null; }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        String name = cmd.getName().toLowerCase(Locale.ROOT);

        if (name.equals("setcontract")) {
            if (args.length != 3 || !TIERS.contains(args[0].toLowerCase(Locale.ROOT))
                    || !List.of("reward", "cost", "minutes").contains(args[1])) return false;
            Integer n = number(args[2]);
            if (n == null || n < 0) return false;
            getConfig().set("contracts." + args[0].toLowerCase(Locale.ROOT) + "." + args[1], n);
            saveConfig();
            sender.sendMessage("Updated.");
            return true;
        }
        if (name.equals("unglow")) {
            if (args.length != 1) return false;
            Player t = Bukkit.getPlayerExact(args[0]);
            if (t == null) { sender.sendMessage("Player must be online."); return true; }
            data.set("glow." + t.getUniqueId(), null);
            save();
            t.removePotionEffect(PotionEffectType.GLOWING);
            sender.sendMessage("Glow removed.");
            return true;
        }
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Players only.");
            return true;
        }
        UUID id = p.getUniqueId();

        switch (name) {
            case "balance" -> p.sendMessage("Balance: " + balance(id) + " coins");
            case "withdraw" -> {
                Integer n = args.length == 1 ? number(args[0]) : null;
                if (n == null || n < 1 || n > 500) return false;
                if (balance(id) < n) { p.sendMessage("Not enough coins."); return true; }
                addBalance(id, -n);
                // Up to 99 as loose coins; bigger amounts become one item worth up to 500
                if (n <= 99) {
                    ItemStack s = coin(1);
                    s.setAmount(n);
                    give(p, s);
                } else {
                    give(p, coin(n));
                }
            }
            case "contract" -> {
                if (args.length != 2 || !TIERS.contains(args[0].toLowerCase(Locale.ROOT))) return false;
                String tier = args[0].toLowerCase(Locale.ROOT);
                Player t = Bukkit.getPlayerExact(args[1]);
                if (t == null || t.equals(p)) { p.sendMessage("Pick another online player."); return true; }
                String path = "contract." + id;
                if (System.currentTimeMillis() < data.getLong(path + ".expires")) {
                    p.sendMessage("You already have an active contract.");
                    return true;
                }
                int cost = getConfig().getInt("contracts." + tier + ".cost");
                int minutes = getConfig().getInt("contracts." + tier + ".minutes");
                if (balance(id) < cost) { p.sendMessage("You need " + cost + " coins."); return true; }
                addBalance(id, -cost);
                data.set(path + ".target", t.getUniqueId().toString());
                data.set(path + ".tier", tier);
                data.set(path + ".expires", System.currentTimeMillis() + minutes * 60_000L);
                save();
                p.sendMessage(tier + " contract on " + t.getName() + " for " + minutes + " minutes.");
            }
            case "trackervillager" -> {
                if (args.length == 1 && args[0].equalsIgnoreCase("remove")) {
                    p.getNearbyEntities(5, 5, 5).stream()
                            .filter(x -> x.getPersistentDataContainer().has(villagerKey, PersistentDataType.BYTE))
                            .forEach(Entity::remove);
                    p.sendMessage("Removed nearby tracker villagers.");
                } else {
                    p.getWorld().spawn(p.getLocation(), Villager.class, v -> {
                        v.customName(plain("Tracker Seller", NamedTextColor.GOLD));
                        v.setCustomNameVisible(true);
                        v.setAI(false);
                        v.setInvulnerable(true);
                        v.setPersistent(true);
                        v.setRemoveWhenFarAway(false);
                        v.getPersistentDataContainer().set(villagerKey, PersistentDataType.BYTE, (byte) 1);
                    });
                }
            }
            case "shop" -> {
                Integer n = args.length == 2 ? number(args[1]) : null;
                if (n == null || n < 0) return false;
                if (args[0].equalsIgnoreCase("add")) {
                    ItemStack held = p.getInventory().getItemInMainHand();
                    if (held.getType().isAir()) { p.sendMessage("Hold the item to sell."); return true; }
                    for (int slot = 1; slot < 54; slot++) {
                        if (data.contains("shop." + slot)) continue;
                        data.set("shop." + slot + ".item", held.clone());
                        data.set("shop." + slot + ".price", n);
                        save();
                        p.sendMessage("Added to slot " + slot);
                        return true;
                    }
                    p.sendMessage("The shop is full.");
                } else if (args[0].equalsIgnoreCase("remove") && n >= 1 && n < 54) {
                    data.set("shop." + n, null);
                    save();
                    p.sendMessage("Removed slot " + n);
                } else return false;
            }
            default -> { return false; }
        }
        return true;
    }
}
