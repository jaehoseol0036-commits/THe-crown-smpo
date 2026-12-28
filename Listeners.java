package me.crowned.smp;

import net.kyori.adventure.text.Component;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.*;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.projectiles.ProjectileSource;

import java.util.*;

public final class Listeners implements Listener {
    static final Set<PotionEffectType> BAD = Set.of(PotionEffectType.POISON, PotionEffectType.WITHER,
            PotionEffectType.SLOWNESS, PotionEffectType.WEAKNESS, PotionEffectType.BLINDNESS,
            PotionEffectType.DARKNESS, PotionEffectType.NAUSEA, PotionEffectType.HUNGER,
            PotionEffectType.MINING_FATIGUE, PotionEffectType.LEVITATION);

    private final CrownedPlugin plugin;
    private final Abilities abilities;
    private final Random random = new Random();
    private final Map<UUID, Long> clicked = new HashMap<>();
    private final Map<UUID, Long> dropped = new HashMap<>();
    private final Map<UUID, Integer> hits = new HashMap<>();
    private final Set<String> provoked = new HashSet<>();

    Listeners(CrownedPlugin plugin, Abilities abilities) {
        this.plugin = plugin;
        this.abilities = abilities;
    }

    private boolean chance(int percent) { return random.nextInt(100) < percent; }

    private Power active(Entity e) {
        return e instanceof Player p && !plugin.disabled(p) && !abilities.stunnedNow(p) ? plugin.power(p) : null;
    }

    private void use(Player p, int slot) {
        Power power = plugin.power(p);
        if (power == null) return;
        long now = System.currentTimeMillis();
        if (now - clicked.getOrDefault(p.getUniqueId(), 0L) < 200) return;
        clicked.put(p.getUniqueId(), now);
        String key = null;
        if (plugin.disabled(p) || abilities.stunnedNow(p)) key = "Your powers are disabled!";
        else if (slot == 1 && !plugin.upgraded(p, power)) key = "Ability 2 needs an Upgrader";
        else if (plugin.remaining(p, slot) > 0) key = power.names[slot] + " is on cooldown";
        if (key != null) { p.sendActionBar(Component.text(key)); return; }
        if (abilities.cast(p, power, slot)) plugin.startCooldown(p, power, slot);
    }

    // ---------- clicking ----------
    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || e.getAction() == Action.PHYSICAL) return;
        Player p = e.getPlayer();
        ItemStack stack = p.getInventory().getItemInMainHand();
        String type = plugin.type(stack);
        if (type == null) return;
        boolean right = e.getAction() == Action.RIGHT_CLICK_AIR || e.getAction() == Action.RIGHT_CLICK_BLOCK;
        if (type.equals("ability")) {
            if (right) {
                e.setCancelled(true);
                use(p, p.isSneaking() ? 1 : 0);
            } else if (Bukkit.getCurrentTick() - dropped.getOrDefault(p.getUniqueId(), -100L) > 3) {
                use(p, 2);
            }
            return;
        }
        if (!right) return;
        e.setCancelled(true);
        Power power = plugin.power(p);
        if (power == null) { p.sendMessage("Use /abilitymode first."); return; }
        if (type.equals("upgrader")) {
            if (plugin.upgraded(p, power)) { p.sendMessage("Ability 2 is already unlocked."); return; }
            plugin.upgrade(p, power);
            p.sendMessage(Component.text("Unlocked " + power.names[1] + "!", power.text));
        } else {
            List<Power> others = new ArrayList<>(List.of(Power.values()));
            others.remove(power);
            plugin.setPower(p, others.get(random.nextInt(others.size())));
        }
        stack.setAmount(stack.getAmount() - 1);
        p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1f);
    }

    @EventHandler
    public void onInteractEntity(PlayerInteractEntityEvent e) {
        if (e.getHand() == EquipmentSlot.HAND && "ability".equals(plugin.type(e.getPlayer().getInventory().getItemInMainHand()))) {
            e.setCancelled(true);
            use(e.getPlayer(), e.getPlayer().isSneaking() ? 1 : 0);
        }
    }

    @EventHandler
    public void onDrop(PlayerDropItemEvent e) {
        dropped.put(e.getPlayer().getUniqueId(), (long) Bukkit.getCurrentTick());
        if ("ability".equals(plugin.type(e.getItemDrop().getItemStack()))) e.setCancelled(true);
    }

    // ---------- damage ----------
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        Entity source = e.getDamager();
        if (source instanceof Projectile pr && pr.getShooter() instanceof Entity s) source = s;
        Entity victim = e.getEntity();

        if (victim.getUniqueId().equals(abilities.summons.get(source.getUniqueId()))
                || (e.getDamager().getScoreboardTags().contains("crowned") && victim.equals(source))
                || source.getUniqueId().equals(abilities.spheres.get(victim.getUniqueId()))) {
            e.setCancelled(true);
            return;
        }
        // Ability hits: force the exact amount (this also cancels difficulty scaling).
        if (abilities.abilityDamage) e.setDamage(abilities.abilityAmount);
        else if (abilities.cageWardens.contains(source.getUniqueId())
                && source instanceof LivingEntity warden && victim instanceof LivingEntity target) {
            // Every cage warden attack becomes exactly 2 hearts.
            e.setCancelled(true);
            Bukkit.getScheduler().runTask(plugin, () -> abilities.hurt(warden, target, 2));
            return;
        }

        Power vp = active(victim);
        if (vp == Power.OVERMIND && chance(15)) {
            e.setCancelled(true);
            victim.sendActionBar(Component.text("Dodged!"));
            return;
        }
        if (vp == Power.GOLEM) e.setDamage(e.getDamage() * 0.85);
        if (vp == Power.ENDER && chance(20))
            victim.setVelocity(victim.getLocation().getDirection().setY(0).normalize().multiply(-1).setY(0.35));
        if (vp == Power.ATTRIBUTE && chance(20))
            ((Player) victim).addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, 60, 1));

        long now = System.currentTimeMillis();
        if (source instanceof Player a && victim instanceof LivingEntity) {
            provoked.add(victim.getUniqueId() + ":" + a.getUniqueId());
            if (victim instanceof Player) {
                abilities.fought.put(a.getUniqueId(), now);
                abilities.fought.put(victim.getUniqueId(), now);
            }
        }

        // direct melee hits only
        if (abilities.abilityDamage || !(e.getDamager() instanceof Player a) || !(victim instanceof LivingEntity target)
                || e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        if ("ability".equals(plugin.type(a.getInventory().getItemInMainHand())))
            Bukkit.getScheduler().runTask(plugin, () -> use(a, 2));
        Power power = active(a);
        if (power == null) return;
        int n = hits.merge(a.getUniqueId(), 1, Integer::sum);
        switch (power) {
            case NULL -> { if (chance(10)) plugin.disable(target, 10); }
            case LIFE -> {
                if (n % 4 == 0) Bukkit.getScheduler().runTask(plugin, () -> {
                    if (target.isDead()) return;
                    abilities.hurt(a, target, 1);
                    abilities.heal(a, 1);
                });
            }
            case LIGHTNING -> { if (n % 5 == 0) abilities.stun(target, 12); }
            case GOLEM -> {
                if (chance(15)) Bukkit.getScheduler().runTask(plugin,
                        () -> target.setVelocity(target.getVelocity().setY(0.9)));
            }
            case RIFT -> {
                if (chance(20)) Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    if (target.isDead()) return;
                    target.getWorld().spawnParticle(Particle.REVERSE_PORTAL, target.getLocation().add(0, 1, 0), 30);
                    abilities.hurt(a, target, 1);
                }, 10L);
            }
            default -> { }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        Power power = active(e.getEntity());
        if (power == null) return;
        switch (e.getCause()) {
            case FALL -> { if (power == Power.AETHER) e.setCancelled(true); }
            case LIGHTNING -> { if (power == Power.LIGHTNING) e.setCancelled(true); }
            case ENTITY_EXPLOSION, BLOCK_EXPLOSION -> { if (power == Power.TNT) e.setDamage(e.getDamage() * 0.1); }
            default -> { }
        }
    }

    @EventHandler
    public void onDeath(EntityDeathEvent e) {
        Player killer = e.getEntity().getKiller();
        if (abilities.summons.containsKey(e.getEntity().getUniqueId())
                || abilities.spheres.containsKey(e.getEntity().getUniqueId())) {
            e.getDrops().clear();
            e.setDroppedExp(0);
            return;
        }
        if (killer == null) return;
        Power power = active(killer);
        if (power == Power.NULL) abilities.heal(killer, 5);
        if (power == Power.NECROMANCER && e.getEntity() instanceof Enemy) {
            EntityType t = e.getEntityType();
            if (t == EntityType.WITHER || t == EntityType.ENDER_DRAGON || t == EntityType.WARDEN
                    || t == EntityType.ELDER_GUARDIAN) return;
            var data = killer.getPersistentDataContainer();
            String souls = data.getOrDefault(plugin.soulsKey, PersistentDataType.STRING, "");
            long count = souls.chars().filter(c -> c == ',').count();
            if (count >= 5) return;
            data.set(plugin.soulsKey, PersistentDataType.STRING, souls + t.name() + ",");
            killer.sendActionBar(Component.text("Soul captured (" + (count + 1) + "/5)"));
        }
    }

    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent e) {
        e.getDrops().removeIf(s -> "ability".equals(plugin.type(s)));
        abilities.clear(e.getEntity());
    }

    // ---------- passives and effects ----------
    @EventHandler(ignoreCancelled = true)
    public void onHeal(EntityRegainHealthEvent e) {
        if (abilities.noHeal.getOrDefault(e.getEntity().getUniqueId(), 0L) > System.currentTimeMillis()
                && active(e.getEntity()) != Power.DEBUFF) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onEffect(EntityPotionEffectEvent e) {
        if (e.getNewEffect() == null) return;
        PotionEffectType type = e.getNewEffect().getType();
        Power power = active(e.getEntity());
        if (power == Power.DEBUFF && BAD.contains(type)) e.setCancelled(true);
        if (power == Power.SILENCE && (type.equals(PotionEffectType.BLINDNESS) || type.equals(PotionEffectType.DARKNESS)))
            e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onTarget(EntityTargetLivingEntityEvent e) {
        if (!(e.getTarget() instanceof Player p)) return;
        UUID mob = e.getEntity().getUniqueId();
        if (p.getUniqueId().equals(abilities.summons.get(mob))) { e.setCancelled(true); return; }
        if (abilities.summons.containsKey(mob) || provoked.contains(mob + ":" + p.getUniqueId())) return;
        Power power = active(p);
        boolean unnoticed = power == Power.SILENCE && Math.floorMod(Objects.hash(mob, p.getUniqueId()), 10) < 6;
        Entity m = e.getEntity();
        boolean undead = m instanceof Zombie || m instanceof AbstractSkeleton || m instanceof Phantom
                || m instanceof Zoglin || m instanceof Wither;
        if (unnoticed || (power == Power.NECROMANCER && undead)) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        if (abilities.stunnedNow(e.getPlayer()) && (e.getFrom().getX() != e.getTo().getX() || e.getFrom().getZ() != e.getTo().getZ())) {
            var to = e.getFrom().clone();
            to.setDirection(e.getTo().getDirection());
            e.setTo(to);
        }
    }

    // ---------- projectiles, blocks, portals ----------
    @EventHandler
    public void onProjectile(ProjectileHitEvent e) {
        Projectile pr = e.getEntity();
        if (!abilities.shots.containsKey(pr.getUniqueId())) return;
        ProjectileSource shooter = pr.getShooter();
        abilities.landed(shooter instanceof Player p ? p : null, pr.getUniqueId(), pr.getLocation(), e.getHitEntity());
    }

    @EventHandler
    public void onExplode(EntityExplodeEvent e) {
        if (e.getEntity().getScoreboardTags().contains("crowned")) e.blockList().clear();
        e.blockList().removeIf(abilities.tempBlocks::containsKey);
    }

    @EventHandler
    public void onBlockExplode(org.bukkit.event.block.BlockExplodeEvent e) {
        e.blockList().removeIf(abilities.tempBlocks::containsKey);
    }

    @EventHandler(ignoreCancelled = true)
    public void onChangeBlock(EntityChangeBlockEvent e) {
        if (e.getEntity().getScoreboardTags().contains("crowned") || abilities.tempBlocks.containsKey(e.getBlock()))
            e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Block b = e.getBlock();
        if (abilities.tempBlocks.containsKey(b)) { e.setCancelled(true); return; }
        Player p = e.getPlayer();
        if (active(p) != Power.WEALTH || p.getGameMode() == GameMode.CREATIVE || !e.isDropItems()
                || b.getState() instanceof TileState) return;
        ItemStack tool = p.getInventory().getItemInMainHand();
        String name = tool.getType().name();
        if (!(name.endsWith("_PICKAXE") || name.endsWith("_AXE")) || tool.containsEnchantment(Enchantment.SILK_TOUCH)
                || tool.getEnchantmentLevel(Enchantment.FORTUNE) >= 4) return;
        ItemStack lucky = tool.clone();
        lucky.addUnsafeEnchantment(Enchantment.FORTUNE, 4);
        e.setDropItems(false);
        for (ItemStack drop : b.getDrops(lucky, p)) b.getWorld().dropItemNaturally(b.getLocation(), drop);
    }

    @EventHandler
    public void onPortal(PlayerPortalEvent e) {
        if (abilities.blackout.getOrDefault(e.getPlayer().getUniqueId(), 0L) > System.currentTimeMillis())
            e.setCancelled(true);
    }

    @EventHandler
    public void onEntityPortal(EntityPortalEvent e) {
        if (abilities.tempBlocks.containsKey(e.getFrom().getBlock())) e.setCancelled(true);
    }

    @EventHandler
    public void onSlimeSplit(SlimeSplitEvent e) {
        if (abilities.spheres.containsKey(e.getEntity().getUniqueId())) e.setCancelled(true);
    }

    // ---------- crafting and /give ----------
    @EventHandler
    public void onCraft(PrepareItemCraftEvent e) {
        for (ItemStack s : e.getInventory().getMatrix())
            if (plugin.type(s) != null) e.getInventory().setResult(null);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        if (plugin.handleGive(e.getPlayer(), e.getMessage())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onConsole(ServerCommandEvent e) {
        if (plugin.handleGive(e.getSender(), e.getCommand())) e.setCancelled(true);
    }
}
