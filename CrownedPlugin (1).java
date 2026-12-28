package me.crowned.smp;

import io.papermc.paper.scoreboard.numbers.NumberFormat;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.*;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.*;

import java.util.*;

public final class CrownedPlugin extends JavaPlugin {
    public NamespacedKey itemKey, powerKey, upgradeKey, soulsKey;
    private final Map<UUID, long[]> cooldowns = new HashMap<>();
    private final Set<UUID> sidebarShown = new HashSet<>();
    public final Map<UUID, Long> disabledUntil = new HashMap<>();
    private Abilities abilities;

    @Override
    public void onEnable() {
        itemKey = new NamespacedKey(this, "item");
        powerKey = new NamespacedKey(this, "power");
        upgradeKey = new NamespacedKey(this, "upgrades");
        soulsKey = new NamespacedKey(this, "souls");
        for (Power p : Power.values())
            for (int i = 0; i < 3; i++)
                getConfig().addDefault("cooldowns." + p.name() + ".ability" + (i + 1), p.cooldowns[i]);
        getConfig().options().copyDefaults(true);
        saveConfig();
        abilities = new Abilities(this);
        getServer().getPluginManager().registerEvents(new Listeners(this, abilities), this);
        getServer().getScheduler().runTaskTimer(this, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) sidebar(p);
            abilities.tick();
        }, 20L, 10L);
    }

    @Override
    public void onDisable() {
        if (abilities != null) abilities.cleanup();
    }

    // ---------- player data ----------
    public Power power(Player p) {
        return Power.parse(p.getPersistentDataContainer().get(powerKey, PersistentDataType.STRING));
    }

    public void setPower(Player p, Power power) {
        p.getPersistentDataContainer().set(powerKey, PersistentDataType.STRING, power.name());
        abilities.clear(p);
        p.sendMessage(Component.text("Your power is now " + power.name(), power.text));
    }

    public boolean upgraded(Player p, Power power) {
        String s = p.getPersistentDataContainer().getOrDefault(upgradeKey, PersistentDataType.STRING, "");
        return Arrays.asList(s.split(",")).contains(power.name());
    }

    public void upgrade(Player p, Power power) {
        String s = p.getPersistentDataContainer().getOrDefault(upgradeKey, PersistentDataType.STRING, "");
        p.getPersistentDataContainer().set(upgradeKey, PersistentDataType.STRING, s + power.name() + ",");
    }

    public boolean disabled(Player p) {
        return disabledUntil.getOrDefault(p.getUniqueId(), 0L) > System.currentTimeMillis();
    }

    public void disable(Entity e, double seconds) {
        if (!(e instanceof Player p) || power(p) == null) return;
        disabledUntil.merge(p.getUniqueId(), System.currentTimeMillis() + (long) (seconds * 1000), Math::max);
        p.sendActionBar(Component.text("Your powers are disabled!", NamedTextColor.RED));
    }

    public long remaining(Player p, int slot) {
        long[] c = cooldowns.get(p.getUniqueId());
        return c == null ? 0 : Math.max(0, c[slot] - System.currentTimeMillis());
    }

    public void startCooldown(Player p, Power power, int slot) {
        double secs = getConfig().getInt("cooldowns." + power.name() + ".ability" + (slot + 1), power.cooldowns[slot]);
        if (hasEgg(p)) secs /= 2;
        cooldowns.computeIfAbsent(p.getUniqueId(), k -> new long[3])[slot] = System.currentTimeMillis() + (long) (secs * 1000);
    }

    /** The star is in the main hand, so "holding" the egg means offhand. */
    public boolean hasEgg(Player p) {
        return p.getInventory().getItemInOffHand().getType() == Material.DRAGON_EGG
                || p.getInventory().getItemInMainHand().getType() == Material.DRAGON_EGG;
    }

    // ---------- items ----------
    public ItemStack item(String type, int amount) {
        Material m = switch (type) {
            case "upgrader" -> Material.HEART_OF_THE_SEA;
            case "reroller" -> Material.ECHO_SHARD;
            default -> Material.NETHER_STAR;
        };
        String name = switch (type) {
            case "upgrader" -> "Power Upgrader";
            case "reroller" -> "Power Reroller";
            default -> "Ability Star";
        };
        String lore = switch (type) {
            case "upgrader" -> "Right-click to unlock Ability 2";
            case "reroller" -> "Right-click for a new random power";
            default -> "Right-click / Sneak+Right-click / Left-click";
        };
        ItemStack stack = new ItemStack(m, amount);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(name, NamedTextColor.GOLD).decoration(TextDecoration.ITALIC, false));
        meta.lore(List.of(Component.text(lore, NamedTextColor.GRAY)));
        meta.setEnchantmentGlintOverride(true);
        meta.getPersistentDataContainer().set(itemKey, PersistentDataType.STRING, type);
        stack.setItemMeta(meta);
        return stack;
    }

    public String type(ItemStack s) {
        if (s == null || !s.hasItemMeta()) return null;
        return s.getItemMeta().getPersistentDataContainer().get(itemKey, PersistentDataType.STRING);
    }

    private boolean hasStar(Player p) {
        for (ItemStack s : p.getInventory().getContents()) if ("ability".equals(type(s))) return true;
        return false;
    }

    // ---------- commands ----------
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("abilitymode")) {
            if (!(sender instanceof Player p)) return true;
            if (power(p) == null) {
                Power[] all = Power.values();
                setPower(p, all[new Random().nextInt(all.length)]);
            }
            if (hasStar(p)) p.sendMessage("You already have an Ability Star.");
            else if (p.getInventory().firstEmpty() == -1) p.sendMessage("Free up an inventory slot first.");
            else p.getInventory().addItem(item("ability", 1));
            return true;
        }
        if (args.length != 2) return false;
        Player target = Bukkit.getPlayerExact(args[0]);
        Power power = Power.parse(args[1]);
        if (target == null || power == null) sender.sendMessage("Unknown player or power.");
        else setPower(target, power);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (command.getName().equalsIgnoreCase("abilitypower") && args.length == 2)
            return Arrays.stream(Power.values()).map(Enum::name)
                    .filter(n -> n.startsWith(args[1].toUpperCase())).toList();
        return null;
    }

    /** Handles "/give <player> reroller|upgrader [amount]". Returns false for normal /give. */
    public boolean handleGive(CommandSender sender, String line) {
        String[] a = line.trim().replaceFirst("^/", "").split("\\s+");
        if (a.length < 3 || !(a[0].equalsIgnoreCase("give") || a[0].equalsIgnoreCase("minecraft:give"))) return false;
        String type = a[2].toLowerCase();
        if (!type.equals("reroller") && !type.equals("upgrader")) return false;
        if (!sender.hasPermission("crownedsmp.admin")) {
            sender.sendMessage("Only admins can give that item.");
            return true;
        }
        int amount = 1;
        try {
            if (a.length > 3) amount = Math.clamp(Integer.parseInt(a[3]), 1, 64);
        } catch (NumberFormatException e) {
            sender.sendMessage("Amount must be a number.");
            return true;
        }
        int count = 0;
        try {
            for (Entity e : Bukkit.selectEntities(sender, a[1])) {
                if (!(e instanceof Player p)) continue;
                p.getInventory().addItem(item(type, amount)).values()
                        .forEach(left -> p.getWorld().dropItem(p.getLocation(), left));
                count++;
            }
        } catch (IllegalArgumentException e) {
            count = 0;
        }
        sender.sendMessage(count == 0 ? "No player found." : "Gave " + amount + " " + type + " to " + count + " player(s).");
        return true;
    }

    // ---------- right-side popup ----------
    private void sidebar(Player p) {
        Power power = power(p);
        if (power == null || !hasStar(p)) {
            if (sidebarShown.remove(p.getUniqueId()))
                p.setScoreboard(Bukkit.getScoreboardManager().getMainScoreboard());
            return;
        }
        if (sidebarShown.add(p.getUniqueId()) || p.getScoreboard().getObjective("crowned") == null) {
            Scoreboard board = Bukkit.getScoreboardManager().getNewScoreboard();
            Objective o = board.registerNewObjective("crowned", Criteria.DUMMY,
                    Component.text("CROWNED SMP", NamedTextColor.GOLD));
            o.setDisplaySlot(DisplaySlot.SIDEBAR);
            p.setScoreboard(board);
        }
        Objective o = p.getScoreboard().getObjective("crowned");
        List<Component> lines = new ArrayList<>();
        lines.add(Component.text("Power: ", NamedTextColor.GRAY).append(Component.text(power.name(), power.text)));
        String[] keys = {"RClick", "Sneak+RClick", "LClick"};
        for (int i = 0; i < 3; i++) {
            long left = remaining(p, i);
            Component state;
            if (i == 1 && !upgraded(p, power)) state = Component.text("LOCKED", NamedTextColor.DARK_GRAY);
            else if (left > 0) {
                long s = (left + 999) / 1000;
                state = Component.text(String.format("%d:%02d", s / 60, s % 60), NamedTextColor.RED);
            } else state = Component.text("READY", NamedTextColor.GREEN);
            lines.add(Component.text(keys[i], NamedTextColor.YELLOW));
            lines.add(Component.text(" " + power.names[i] + " ", NamedTextColor.WHITE).append(state));
        }
        lines.add(Component.text("Passive: " + power.passive, NamedTextColor.AQUA));
        String status = disabled(p) ? "POWERS DISABLED" : hasEgg(p) ? "Egg: half cooldowns" : " ";
        lines.add(Component.text(status, disabled(p) ? NamedTextColor.RED : NamedTextColor.LIGHT_PURPLE));
        for (int i = 0; i < lines.size(); i++) {
            Score score = o.getScore("line" + i);
            score.setScore(lines.size() - i);
            score.customName(lines.get(i));
            score.numberFormat(NumberFormat.blank());
        }
    }
}
