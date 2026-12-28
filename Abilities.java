package me.crowned.smp;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.time.Duration;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

public final class Abilities {
    private final CrownedPlugin plugin;
    private final Random random = new Random();

    /** True while the plugin itself is dealing damage, so melee passives don't trigger. */
    boolean abilityDamage;
    /** Exact health the current ability hit should remove. */
    double abilityAmount;
    final Map<UUID, UUID> summons = new HashMap<>();          // summon -> owner
    final Set<UUID> cageWardens = new HashSet<>();
    final Map<UUID, UUID> spheres = new HashMap<>();          // sphere core -> owner
    final Map<Block, BlockData> tempBlocks = new HashMap<>();
    final Set<Entity> tempEntities = new HashSet<>();
    final Map<UUID, Long> fought = new HashMap<>();
    final Map<UUID, Long> noHeal = new HashMap<>();
    final Map<UUID, Long> stunned = new HashMap<>();
    final Map<UUID, Long> blackout = new HashMap<>();
    final Map<UUID, Consumer<Location>> shots = new HashMap<>(); // projectile -> on hit
    final Map<UUID, Entity> shotHits = new HashMap<>();
    private final Map<UUID, List<Bomb>> bombs = new HashMap<>();
    private final Map<UUID, Integer> thrown = new HashMap<>();

    private static final class Bomb {
        ItemDisplay display;
        Entity stuckTo;
        Vector offset;
    }

    Abilities(CrownedPlugin plugin) { this.plugin = plugin; }

    // =============== helpers ===============
    private void later(long ticks, Runnable r) {
        Bukkit.getScheduler().runTaskLater(plugin, r, ticks);
    }

    private void repeat(int period, int times, IntConsumer body) {
        int[] i = {0};
        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            if (i[0] >= times) { task.cancel(); return; }
            body.accept(i[0]++);
        }, 0L, period);
    }

    boolean enemy(Player owner, Entity e) {
        if (!(e instanceof LivingEntity le) || e.equals(owner) || e instanceof ArmorStand || le.isDead()) return false;
        if (owner.getUniqueId().equals(summons.get(e.getUniqueId()))) return false;
        if (owner.getUniqueId().equals(spheres.get(e.getUniqueId()))) return false;
        if (e instanceof Tameable t && owner.equals(t.getOwner())) return false;
        return !(e instanceof Player p)
                || p.getGameMode() == GameMode.SURVIVAL || p.getGameMode() == GameMode.ADVENTURE;
    }

    private List<LivingEntity> near(Player owner, Location at, double radius) {
        List<LivingEntity> list = new ArrayList<>();
        for (Entity e : at.getWorld().getNearbyEntities(at, radius, radius, radius))
            if (enemy(owner, e) && e.getLocation().distanceSquared(at) <= radius * radius) list.add((LivingEntity) e);
        return list;
    }

    private LivingEntity looking(Player p, double range) {
        var hit = p.getWorld().rayTrace(p.getEyeLocation(), p.getEyeLocation().getDirection(), range,
                FluidCollisionMode.NEVER, true, 0.6, e -> enemy(p, e));
        return hit != null && hit.getHitEntity() instanceof LivingEntity le ? le : null;
    }

    private Location aim(Player p, double range) {
        var hit = p.rayTraceBlocks(range);
        if (hit != null) return hit.getHitPosition().toLocation(p.getWorld());
        return p.getEyeLocation().add(p.getEyeLocation().getDirection().multiply(range));
    }

    /**
     * The listed hearts are what a player in full Protection IV diamond actually loses,
     * so this ignores armour and enchantments. Resistance and absorption still work.
     */
    void hurt(LivingEntity attacker, LivingEntity victim, double hearts) {
        boolean before = abilityDamage;
        double beforeAmount = abilityAmount;
        abilityDamage = true;
        abilityAmount = hearts * 2;
        try {
            victim.setNoDamageTicks(0);
            victim.damage(hearts * 2, DamageSource.builder(DamageType.SONIC_BOOM)
                    .withCausingEntity(attacker).withDirectEntity(attacker).build());
        } finally {
            abilityDamage = before;
            abilityAmount = beforeAmount;
        }
    }

    void heal(LivingEntity e, double hearts) {
        if (e.isDead() || noHeal.getOrDefault(e.getUniqueId(), 0L) > System.currentTimeMillis()) return;
        AttributeInstance max = e.getAttribute(Attribute.MAX_HEALTH);
        e.setHealth(Math.min(max == null ? 20 : max.getValue(), e.getHealth() + hearts * 2));
    }

    private void effect(LivingEntity e, PotionEffectType type, int seconds, int level) {
        e.addPotionEffect(new PotionEffect(type, seconds * 20, level - 1));
    }

    private void dust(Location at, Color color, int count, double spread) {
        at.getWorld().spawnParticle(Particle.DUST, at, count, spread, spread, spread, 0,
                new Particle.DustOptions(color, 1.6f));
    }

    private void fx(Location at, Particle particle, int count, double spread) {
        at.getWorld().spawnParticle(particle, at, count, spread, spread, spread, 0.05);
    }

    private void sound(Location at, Sound s, float pitch) {
        at.getWorld().playSound(at, s, 1.5f, pitch);
    }

    private void ring(Location center, double radius, Color color) {
        for (int a = 0; a < 360; a += 10)
            dust(center.clone().add(Math.cos(Math.toRadians(a)) * radius, 0.2, Math.sin(Math.toRadians(a)) * radius), color, 1, 0);
    }

    private void line(Location from, Location to, Color color) {
        Vector step = to.toVector().subtract(from.toVector());
        int points = Math.max(1, (int) (step.length() * 4));
        step.multiply(1.0 / points);
        Location l = from.clone();
        for (int i = 0; i < points; i++)
            l.getWorld().spawnParticle(Particle.DUST, l.add(step), 1, 0, 0, 0, 0, new Particle.DustOptions(color, 0.6f));
    }

    /** The "cooler" second-ability entrance: title, shockwave rings and a double helix. */
    private void ultimate(Player p, Power power) {
        p.showTitle(Title.title(Component.empty(), Component.text("✦ " + power.names[1] + " ✦", power.text),
                Title.Times.times(Duration.ofMillis(100), Duration.ofMillis(900), Duration.ofMillis(300))));
        sound(p.getLocation(), Sound.BLOCK_BEACON_ACTIVATE, 0.7f);
        sound(p.getLocation(), Sound.ENTITY_ENDER_DRAGON_GROWL, 1.6f);
        Location base = p.getLocation();
        repeat(2, 10, i -> {
            ring(base, 0.6 * (i + 1), power.color);
            for (int s = 0; s < 2; s++) {
                double a = i * 0.8 + s * Math.PI;
                dust(base.clone().add(Math.cos(a), i * 0.25, Math.sin(a)), power.color, 4, 0.05);
            }
        });
    }

    private <T extends LivingEntity> T summon(Player owner, Location at, Class<T> type, int seconds) {
        T mob = at.getWorld().spawn(at, type);
        mob.setPersistent(false);
        mob.setRemoveWhenFarAway(false);
        summons.put(mob.getUniqueId(), owner.getUniqueId());
        tempEntities.add(mob);
        fx(at.clone().add(0, 1, 0), Particle.LARGE_SMOKE, 30, 0.5);
        later(seconds * 20L, () -> {
            summons.remove(mob.getUniqueId());
            cageWardens.remove(mob.getUniqueId());
            mob.remove();
        });
        return mob;
    }

    private void tempBlock(Block b, Material m) {
        if (!b.isReplaceable() || tempBlocks.containsKey(b)) return;
        tempBlocks.put(b, b.getBlockData());
        b.setType(m, false);
    }

    private void restore(Collection<Block> blocks) {
        for (Block b : blocks) {
            BlockData old = tempBlocks.remove(b);
            if (old != null) b.setBlockData(old, false);
        }
    }

    void stun(LivingEntity e, int ticks) {
        stunned.put(e.getUniqueId(), System.currentTimeMillis() + ticks * 50L);
        effect(e, PotionEffectType.SLOWNESS, Math.max(1, ticks / 20), 7);
        fx(e.getLocation().add(0, 1, 0), Particle.ELECTRIC_SPARK, 20, 0.4);
        if (e instanceof Mob m) {
            m.setAI(false);
            later(ticks, () -> m.setAI(true));
        }
    }

    boolean stunnedNow(Entity e) {
        return stunned.getOrDefault(e.getUniqueId(), 0L) > System.currentTimeMillis();
    }

    private ItemDisplay display(Location at, Material m, float scale, boolean sword) {
        ItemDisplay d = at.getWorld().spawn(at, ItemDisplay.class);
        d.setPersistent(false);
        d.setItemStack(new ItemStack(m));
        AxisAngle4f turn = new AxisAngle4f(sword ? (float) Math.toRadians(-135) : 0f, 0, 0, 1);
        d.setTransformation(new Transformation(new Vector3f(), turn, new Vector3f(scale, scale, scale), new AxisAngle4f()));
        tempEntities.add(d);
        return d;
    }

    /** Something falls onto a spot, then runs the impact. */
    private void meteor(Location target, Material m, float scale, boolean sword, Runnable impact) {
        ItemDisplay d = display(target.clone().add(0, 20, 0), m, scale, sword);
        repeat(1, 21, i -> {
            if (i < 20) d.teleport(target.clone().add(0, 19 - i, 0));
            else { d.remove(); tempEntities.remove(d); impact.run(); }
        });
    }

    private void boom(Player p, Location at, double radius, double hearts) {
        fx(at, Particle.EXPLOSION_EMITTER, 1, 0);
        sound(at, Sound.ENTITY_GENERIC_EXPLODE, 1f);
        for (LivingEntity e : near(p, at, radius)) hurt(p, e, hearts);
    }

    private void push(Entity e, Location from, double power, double up) {
        Vector v = e.getLocation().toVector().subtract(from.toVector()).setY(0);
        if (v.lengthSquared() < 0.01) v = new Vector(1, 0, 0);
        e.setVelocity(v.normalize().multiply(power).setY(up));
    }

    private void shoot(Player p, Material look, Consumer<Location> onHit) {
        Snowball ball = p.launchProjectile(Snowball.class, p.getEyeLocation().getDirection().multiply(1.6));
        ball.setItem(new ItemStack(look));
        shots.put(ball.getUniqueId(), onHit);
    }

    private void tempAttribute(Player p, Attribute attr, String name, double amount,
                               AttributeModifier.Operation op, int seconds) {
        AttributeInstance inst = p.getAttribute(attr);
        if (inst == null) return;
        NamespacedKey key = new NamespacedKey(plugin, name);
        inst.removeModifier(key);
        inst.addTransientModifier(new AttributeModifier(key, amount, op));
        later(seconds * 20L, () -> {
            AttributeInstance now = p.getAttribute(attr);
            if (now == null) return;
            now.removeModifier(key);
            AttributeInstance max = p.getAttribute(Attribute.MAX_HEALTH);
            if (max != null && p.getHealth() > max.getValue()) p.setHealth(max.getValue());
        });
    }

    private Location safeSpot(Player p) {
        World w = p.getWorld();
        for (int tries = 0; tries < 60; tries++) {
            double a = random.nextDouble() * Math.PI * 2, d = 16 + random.nextDouble() * 16;
            int x = p.getLocation().getBlockX() + (int) (Math.cos(a) * d);
            int z = p.getLocation().getBlockZ() + (int) (Math.sin(a) * d);
            for (int y = p.getLocation().getBlockY() + 6; y > p.getLocation().getBlockY() - 8; y--) {
                Block feet = w.getBlockAt(x, y, z);
                if (!feet.getRelative(0, -1, 0).getType().isSolid()) continue;
                boolean clear = true;
                for (int dx = -1; dx <= 2; dx++)
                    for (int dy = 0; dy <= 3; dy++) {
                        Block b = feet.getRelative(dx, dy, 0);
                        if (!b.getType().isAir()) clear = false;
                    }
                if (clear && w.getWorldBorder().isInside(feet.getLocation())) return feet.getLocation();
            }
        }
        return null;
    }

    // =============== casting ===============
    /** slot 0..2. Returns true when the cooldown should start. */
    boolean cast(Player p, Power power, int slot) {
        Location at = p.getLocation();
        Vector dir = at.getDirection();
        Color c = power.color;
        switch (power) {
            case NULL -> {
                if (slot == 0) {
                    Location target = aim(p, 30);
                    Vector side = new Vector(-dir.getZ(), 0, dir.getX()).normalize();
                    Vector fwd = new Vector(dir.getX(), 0, dir.getZ()).normalize();
                    repeat(8, 3, row -> {
                        for (int col = -1; col <= 1; col++) {
                            Location t = target.clone().add(side.clone().multiply(col * 1.5))
                                    .add(fwd.clone().multiply((row - 1) * 1.5));
                            Vector v = t.toVector().subtract(p.getEyeLocation().toVector()).normalize();
                            WitherSkull skull = p.launchProjectile(WitherSkull.class, v);
                            skull.addScoreboardTag("crowned");
                        }
                        sound(p.getLocation(), Sound.ENTITY_WITHER_SHOOT, 1f);
                    });
                } else if (slot == 1) {
                    ultimate(p, power);
                    Location point = aim(p, 12);
                    repeat(3, 10, i -> {
                        dust(point, c, 60, 0.6);
                        ring(point, 5 - i * 0.45, Color.BLACK);
                        for (LivingEntity e : near(p, point, 8)) {
                            line(point, e.getLocation().add(0, 1, 0), c);
                            e.setVelocity(point.toVector().subtract(e.getLocation().toVector()).multiply(0.25));
                        }
                    });
                    later(32, () -> {
                        fx(point, Particle.REVERSE_PORTAL, 200, 1);
                        sound(point, Sound.ENTITY_WITHER_BREAK_BLOCK, 0.6f);
                        for (LivingEntity e : near(p, point, 5)) {
                            hurt(p, e, 3);
                            effect(e, PotionEffectType.WITHER, 5, 1);
                            plugin.disable(e, 2);
                        }
                    });
                } else {
                    if (fought.getOrDefault(p.getUniqueId(), 0L) > System.currentTimeMillis() - 10_000) {
                        p.sendActionBar(Component.text("Can't Blackout while in combat"));
                        return false;
                    }
                    Location spot = safeSpot(p);
                    if (spot == null) {
                        p.sendActionBar(Component.text("No safe spot nearby"));
                        return false;
                    }
                    List<Block> made = new ArrayList<>();
                    for (int dx = -1; dx <= 2; dx++)
                        for (int dy = -1; dy <= 3; dy++) {
                            Block b = spot.getBlock().getRelative(dx, dy, 0);
                            boolean frame = dx == -1 || dx == 2 || dy == -1 || dy == 3;
                            if (!b.isReplaceable()) continue;
                            tempBlock(b, frame ? Material.OBSIDIAN : Material.NETHER_PORTAL);
                            made.add(b);
                        }
                    blackout.put(p.getUniqueId(), System.currentTimeMillis() + 8000);
                    effect(p, PotionEffectType.DARKNESS, 3, 1);
                    Location dest = spot.clone().add(0.5, 0, 0.5);
                    dest.setDirection(dir);
                    p.teleport(dest);
                    sound(dest, Sound.BLOCK_PORTAL_TRAVEL, 1.4f);
                    later(80, () -> restore(made));
                }
            }
            case ENDER -> {
                if (slot == 0) {
                    sound(at, Sound.ENTITY_ENDER_DRAGON_FLAP, 0.6f);
                    for (int i = 1; i <= 7; i++) dust(p.getEyeLocation().add(dir.clone().multiply(i)), c, i * 5, i * 0.2);
                    for (LivingEntity e : near(p, at, 8))
                        if (e.getLocation().toVector().subtract(at.toVector()).normalize().dot(dir) > 0.5) {
                            hurt(p, e, 2.5);
                            push(e, at, 1.8, 0.5);
                        }
                } else if (slot == 1) {
                    ultimate(p, power);
                    Location hole = aim(p, 15).add(0, 1.5, 0);
                    repeat(5, 20, i -> {
                        dust(hole, Color.BLACK, 80, 0.5);
                        ring(hole, 2, c);
                        fx(hole, Particle.PORTAL, 80, 1.5);
                        for (LivingEntity e : near(p, hole, 9))
                            e.setVelocity(hole.toVector().subtract(e.getLocation().toVector()).normalize().multiply(0.55));
                        if (i % 5 == 4) for (LivingEntity e : near(p, hole, 4)) hurt(p, e, 1);
                    });
                } else {
                    LivingEntity t = looking(p, 30);
                    if (!(t instanceof Player)) { p.sendActionBar(Component.text("Look at a player")); return false; }
                    Location behind = t.getLocation().subtract(t.getLocation().getDirection().setY(0).normalize().multiply(1.5));
                    if (!behind.getBlock().isPassable()) behind = t.getLocation();
                    fx(at, Particle.PORTAL, 60, 0.5);
                    p.teleport(behind);
                    sound(behind, Sound.ENTITY_ENDERMAN_TELEPORT, 1f);
                }
            }
            case LIFE -> {
                if (slot == 0) {
                    List<LivingEntity> list = near(p, at, 7);
                    if (list.isEmpty()) return false;
                    for (LivingEntity e : list) {
                        line(e.getLocation().add(0, 1, 0), p.getLocation().add(0, 1, 0), c);
                        hurt(p, e, 2);
                        heal(p, 2);
                    }
                    sound(at, Sound.ENTITY_WITCH_DRINK, 0.8f);
                } else if (slot == 1) {
                    ultimate(p, power);
                    for (PotionEffect e : p.getActivePotionEffects())
                        if (Listeners.BAD.contains(e.getType())) p.removePotionEffect(e.getType());
                    noHeal.remove(p.getUniqueId());
                    p.setFireTicks(0);
                    heal(p, 6);
                    effect(p, PotionEffectType.RESISTANCE, 10, 2);
                    effect(p, PotionEffectType.REGENERATION, 8, 2);
                    for (LivingEntity e : near(p, at, 5)) push(e, at, 1.4, 0.5);
                    repeat(5, 40, i -> {
                        double a = i * 0.6;
                        fx(p.getLocation().add(Math.cos(a), 1 + Math.sin(a * 0.5) * 0.5, Math.sin(a)), Particle.HAPPY_VILLAGER, 6, 0.1);
                    });
                    fx(at.clone().add(0, 2, 0), Particle.TOTEM_OF_UNDYING, 100, 0.6);
                } else {
                    shoot(p, Material.SLIME_BALL, hit -> lifeSphere(p, hit.clone().add(0, 1, 0)));
                }
            }
            case SILENCE -> {
                if (slot == 0) {
                    sound(at, Sound.ENTITY_WARDEN_SONIC_BOOM, 1f);
                    Set<LivingEntity> hit = new HashSet<>();
                    for (int i = 2; i <= 18; i++) {
                        Location l = p.getEyeLocation().add(p.getEyeLocation().getDirection().multiply(i));
                        fx(l, Particle.SONIC_BOOM, 1, 0);
                        hit.addAll(near(p, l, 2));
                    }
                    for (LivingEntity e : hit) hurt(p, e, 3);
                } else if (slot == 1) {
                    ultimate(p, power);
                    LivingEntity t = looking(p, 25);
                    Location mid = (t != null ? t.getLocation() : aim(p, 14)).getBlock().getLocation();
                    List<Block> made = new ArrayList<>();
                    for (int x = -7; x <= 7; x++)
                        for (int z = -7; z <= 7; z++)
                            for (int y = 0; y <= 8; y++)
                                if (Math.abs(x) == 7 || Math.abs(z) == 7 || y == 8) {
                                    Block b = mid.getBlock().getRelative(x, y, z);
                                    if (!b.isReplaceable()) continue;
                                    tempBlock(b, Material.OBSIDIAN);
                                    made.add(b);
                                }
                    int count = 2 + random.nextInt(3);
                    for (int i = 0; i < count; i++) {
                        Warden w = summon(p, mid.clone().add(i % 2 == 0 ? 3.5 : -2.5, 0, i < 2 ? 3.5 : -2.5), Warden.class, 45);
                        cageWardens.add(w.getUniqueId());
                    }
                    sound(mid, Sound.ENTITY_WARDEN_ROAR, 0.8f);
                    later(45 * 20L, () -> restore(made));
                } else {
                    Warden w = summon(p, at.clone().add(dir.clone().setY(0).normalize().multiply(2)), Warden.class, 60);
                    sound(w.getLocation(), Sound.ENTITY_WARDEN_EMERGE, 1f);
                }
            }
            case DEBUFF -> {
                if (slot == 0) {
                    shoot(p, Material.SLIME_BALL, hit -> {
                        fx(hit, Particle.ITEM_SLIME, 60, 0.7);
                        for (LivingEntity e : near(p, hit, 2)) hurt(p, e, 2);
                    });
                    sound(at, Sound.ENTITY_LLAMA_SPIT, 0.7f);
                } else if (slot == 1) {
                    ultimate(p, power);
                    for (LivingEntity e : near(p, at, 3.5)) {
                        noHeal.put(e.getUniqueId(), System.currentTimeMillis() + 10_000);
                        e.sendMessage(Component.text("Your healing is blocked for 10 seconds!"));
                    }
                    repeat(10, 20, i -> {
                        ring(at, 2.5, Color.GREEN);
                        fx(at.clone().add(0, 0.5, 0), Particle.WITCH, 30, 1.5);
                    });
                } else {
                    LivingEntity t = looking(p, 25);
                    if (!(t instanceof Player)) { p.sendActionBar(Component.text("Look at a player")); return false; }
                    effect(t, PotionEffectType.POISON, 10, 2);
                    line(p.getEyeLocation(), t.getEyeLocation(), Color.GREEN);
                    sound(t.getLocation(), Sound.ENTITY_SPIDER_HURT, 0.6f);
                }
            }
            case AETHER -> {
                if (slot == 0) {
                    Vector v = dir.clone().setY(0).normalize().multiply(1.6).setY(0.15);
                    Set<LivingEntity> hit = new HashSet<>();
                    repeat(1, 6, i -> {
                        p.setVelocity(v);
                        fx(p.getLocation().add(0, 1, 0), Particle.CLOUD, 12, 0.3);
                        for (LivingEntity e : near(p, p.getLocation(), 2.5))
                            if (hit.add(e)) { hurt(p, e, 2); push(e, p.getLocation(), 1.2, 0.4); }
                    });
                    sound(at, Sound.ENTITY_BREEZE_WIND_BURST, 1f);
                } else if (slot == 1) {
                    ultimate(p, power);
                    repeat(2, 12, i -> fx(p.getLocation().add(0, 1, 0), Particle.END_ROD, 25, 1.5 - i * 0.1));
                    later(25, () -> {
                        Location here = p.getLocation();
                        repeat(1, 9, i -> ring(here.clone().add(0, 0.5, 0), i + 1, Color.WHITE));
                        boom(p, here, 8, 4);
                        fx(here.clone().add(0, 1, 0), Particle.END_ROD, 300, 3);
                    });
                } else {
                    Location t = aim(p, 30);
                    meteor(t, Material.GOLDEN_SWORD, 7f, true, () -> boom(p, t, 4, 3));
                }
            }
            case RIFT -> {
                if (slot == 0) {
                    LivingEntity t = looking(p, 30);
                    if (t == null) { p.sendActionBar(Component.text("Look at a target")); return false; }
                    line(p.getEyeLocation(), t.getEyeLocation(), c);
                    fx(at.clone().add(0, 1, 0), Particle.REVERSE_PORTAL, 80, 0.4);
                    Location to = t.getLocation();
                    to.setDirection(dir);
                    p.teleport(to);
                    fx(to.clone().add(0, 1, 0), Particle.REVERSE_PORTAL, 80, 0.4);
                    sound(to, Sound.ENTITY_ENDERMAN_TELEPORT, 0.6f);
                } else if (slot == 1) {
                    ultimate(p, power);
                    Location core = aim(p, 15).add(0, 1.5, 0);
                    repeat(4, 12, i -> {
                        dust(core, c, 40, 0.3);
                        ring(core, 6 - i * 0.5, c);
                        ring(core.clone().add(0, 1, 0), 6 - i * 0.5, Color.PURPLE);
                        for (LivingEntity e : near(p, core, 8))
                            e.setVelocity(core.toVector().subtract(e.getLocation().toVector()).multiply(0.22));
                    });
                    later(50, () -> {
                        boom(p, core, 5, 3);
                        for (LivingEntity e : near(p, core, 5)) push(e, core, 1.5, 0.7);
                    });
                } else {
                    List<LivingEntity> list = near(p, at, 7);
                    if (list.isEmpty()) return false;
                    list.forEach(e -> e.setVelocity(new Vector(0, 1.3, 0)));
                    sound(at, Sound.ENTITY_SHULKER_SHOOT, 0.6f);
                    later(18, () -> list.forEach(e -> e.setVelocity(new Vector(0, -2.5, 0))));
                    later(28, () -> list.forEach(e -> { if (!e.isDead()) { hurt(p, e, 2); fx(e.getLocation(), Particle.EXPLOSION, 3, 0.5); } }));
                }
            }
            case WEALTH -> {
                if (slot == 0) {
                    effect(p, PotionEffectType.SPEED, 10, 2);
                    effect(p, PotionEffectType.RESISTANCE, 10, 2);
                    repeat(20, 10, i -> {
                        ring(p.getLocation(), 4, Color.ORANGE);
                        sound(p.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1.5f);
                        for (LivingEntity e : near(p, p.getLocation(), 4)) hurt(p, e, 0.5);
                    });
                } else if (slot == 1) {
                    ultimate(p, power);
                    tempAttribute(p, Attribute.MAX_HEALTH, "emerald_hearts", 6, AttributeModifier.Operation.ADD_NUMBER, 40);
                    heal(p, 3);
                    for (LivingEntity e : near(p, at, 6)) { hurt(p, e, 2); push(e, at, 1.5, 0.6); }
                    repeat(2, 10, i -> {
                        ring(at, i + 1, Color.LIME);
                        fx(at.clone().add(0, 1 + i * 0.2, 0), Particle.HAPPY_VILLAGER, 40, 1 + i * 0.3);
                    });
                    fx(at.clone().add(0, 2, 0), Particle.TOTEM_OF_UNDYING, 120, 0.8);
                } else {
                    Location t = aim(p, 30);
                    repeat(5, 24, i -> {
                        dust(t.clone().add(0, 6, 0), Color.YELLOW, 60, 2.5);
                        dust(t.clone().add(0, 2, 0), Color.ORANGE, 40, 2.5);
                        if (i % 4 == 0) for (LivingEntity e : near(p, t, 5)) {
                            hurt(p, e, 1);
                            effect(e, PotionEffectType.SLOWNESS, 2, 2);
                        }
                    });
                }
            }
            case NECROMANCER -> {
                if (slot == 0) {
                    Location t = aim(p, 15);
                    repeat(10, 16, i -> {
                        ring(t, 5, Color.BLACK);
                        fx(t.clone().add(0, 0.3, 0), Particle.SOUL, 40, 2.5);
                        for (LivingEntity e : near(p, t, 5)) effect(e, PotionEffectType.SLOWNESS, 1, 3);
                        if (i % 2 == 0) heal(p, 0.5);
                    });
                    sound(t, Sound.PARTICLE_SOUL_ESCAPE, 0.6f);
                } else if (slot == 1) {
                    String saved = p.getPersistentDataContainer().getOrDefault(plugin.soulsKey, PersistentDataType.STRING, "");
                    if (saved.isEmpty()) { p.sendActionBar(Component.text("No souls captured. Kill hostile mobs first.")); return false; }
                    ultimate(p, power);
                    int i = 0;
                    for (String name : saved.split(",")) {
                        double a = i++ * Math.PI * 2 / 5;
                        Location l = at.clone().add(Math.cos(a) * 2.5, 0, Math.sin(a) * 2.5);
                        Class<?> type = EntityType.valueOf(name).getEntityClass();
                        if (type == null || !Mob.class.isAssignableFrom(type)) continue;
                        Mob m = summon(p, l, type.asSubclass(Mob.class), 45);
                        effect(m, PotionEffectType.STRENGTH, 45, 1);
                        repeat(2, 10, y -> fx(l.clone().add(0, y * 0.3, 0), Particle.SCULK_SOUL, 4, 0.2));
                    }
                    p.getPersistentDataContainer().remove(plugin.soulsKey);
                } else {
                    boom(p, at, 6, 2.5);
                    for (int i = -1; i <= 1; i++) {
                        Zombie z = summon(p, at.clone().add(i * 2, 0, 2), Zombie.class, 45);
                        z.setAdult();
                        effect(z, PotionEffectType.STRENGTH, 45, 2);
                        effect(z, PotionEffectType.SPEED, 45, 2);
                        effect(z, PotionEffectType.RESISTANCE, 45, 2);
                        z.getEquipment().setHelmet(new ItemStack(Material.IRON_HELMET));
                        z.getEquipment().setHelmetDropChance(0);
                    }
                    sound(at, Sound.ENTITY_ZOMBIE_AMBIENT, 0.5f);
                }
            }
            case ATTRIBUTE -> {
                if (slot == 0) {
                    effect(p, PotionEffectType.SPEED, 12, 2);
                    effect(p, PotionEffectType.HASTE, 12, 2);
                    effect(p, PotionEffectType.RESISTANCE, 12, 1);
                    repeat(5, 48, i -> dust(p.getLocation().add(0, 1, 0), Color.RED, 8, 0.4));
                    sound(at, Sound.ENTITY_RAVAGER_ROAR, 1.2f);
                } else if (slot == 1) {
                    ultimate(p, power);
                    tempAttribute(p, Attribute.SCALE, "titan", -0.5, AttributeModifier.Operation.ADD_SCALAR, 10);
                    effect(p, PotionEffectType.RESISTANCE, 10, 3);
                    effect(p, PotionEffectType.ABSORPTION, 10, 2);
                    for (LivingEntity e : near(p, at, 5)) push(e, at, 1.3, 0.5);
                    repeat(5, 40, i -> ring(p.getLocation().add(0, 0.5, 0), 0.8, Color.SILVER));
                    later(200, () -> {
                        fx(p.getLocation().add(0, 1, 0), Particle.EXPLOSION, 8, 1);
                        for (LivingEntity e : near(p, p.getLocation(), 5)) push(e, p.getLocation(), 1.3, 0.5);
                    });
                } else {
                    boom(p, at, 6, 3);
                    effect(p, PotionEffectType.STRENGTH, 12, 2);
                    effect(p, PotionEffectType.SPEED, 12, 2);
                    effect(p, PotionEffectType.REGENERATION, 12, 2);
                }
            }
            case TNT -> {
                if (slot == 0) return tnt(p);
                Location t = aim(p, 40);
                if (slot == 1) {
                    ultimate(p, power);
                    repeat(4, 5, i -> ring(t, 7 - i, Color.RED));
                    meteor(t, Material.TNT, 4f, false, () -> {
                        boom(p, t, 7, 5);
                        fx(t, Particle.EXPLOSION_EMITTER, 8, 3);
                        for (LivingEntity e : near(p, t, 7)) push(e, t, 1.6, 0.9);
                    });
                } else {
                    Vector fwd = dir.clone().setY(0).normalize();
                    Vector side = new Vector(-fwd.getZ(), 0, fwd.getX());
                    repeat(4, 5, row -> {
                        for (int col = -1; col <= 1; col++) {
                            Location l = t.clone().add(fwd.clone().multiply((row - 2) * 4)).add(side.clone().multiply(col * 4));
                            meteor(l, Material.TNT, 1f, false, () -> boom(p, l, 3, 2));
                        }
                    });
                }
            }
            case LIGHTNING -> {
                if (slot == 0) {
                    effect(p, PotionEffectType.SPEED, 10, 3);
                    repeat(2, 100, i -> dust(p.getLocation().subtract(p.getLocation().getDirection().setY(0).multiply(0.6)).add(0, 1, 0), Color.AQUA, 8, 0.25));
                    sound(at, Sound.ITEM_TRIDENT_THUNDER, 1.6f);
                } else if (slot == 1) {
                    LivingEntity t = looking(p, 30);
                    if (t == null) { p.sendActionBar(Component.text("Look at a target")); return false; }
                    ultimate(p, power);
                    line(p.getEyeLocation(), t.getEyeLocation(), Color.AQUA);
                    repeat(4, 4, i -> t.getWorld().strikeLightningEffect(t.getLocation()));
                    hurt(p, t, 2);
                    stun(t, 40);
                    near(p, t.getLocation(), 4).forEach(e -> line(t.getEyeLocation(), e.getEyeLocation(), Color.YELLOW));
                } else {
                    for (LivingEntity e : near(p, at, 8)) {
                        e.getWorld().strikeLightningEffect(e.getLocation());
                        hurt(p, e, 2);
                        effect(e, PotionEffectType.SLOWNESS, 5, 3);
                    }
                    p.getWorld().strikeLightningEffect(at);
                }
            }
            case GOLEM -> {
                if (slot == 0) {
                    Runnable slam = () -> {
                        Location here = p.getLocation();
                        repeat(1, 6, i -> ring(here, i + 1, Color.fromRGB(120, 90, 60)));
                        sound(here, Sound.ENTITY_IRON_GOLEM_ATTACK, 0.5f);
                        for (LivingEntity e : near(p, here, 6)) { hurt(p, e, 2); push(e, here, 0.5, 0.7); }
                    };
                    slam.run();
                    later(40, slam);
                } else if (slot == 1) {
                    ultimate(p, power);
                    for (int i = 0; i < 16; i++) {
                        double a = i * Math.PI / 8;
                        Location l = at.clone().add(Math.cos(a) * 3, 0.5, Math.sin(a) * 3);
                        ItemDisplay wall = display(l, Material.IRON_BLOCK, 1.2f, false);
                        later(60, () -> { wall.remove(); tempEntities.remove(wall); });
                    }
                    boom(p, at, 6, 2.5);
                    effect(p, PotionEffectType.RESISTANCE, 12, 2);
                    effect(p, PotionEffectType.ABSORPTION, 12, 3);
                    sound(at, Sound.BLOCK_ANVIL_LAND, 0.6f);
                } else {
                    summon(p, at.clone().add(2, 0, 0), IronGolem.class, 60);
                    summon(p, at.clone().add(-2, 0, 0), IronGolem.class, 60);
                    sound(at, Sound.ENTITY_IRON_GOLEM_REPAIR, 0.8f);
                }
            }
            case OVERMIND -> {
                if (slot == 0) {
                    LivingEntity t = looking(p, 30);
                    if (!(t instanceof Player)) { p.sendActionBar(Component.text("Look at a player")); return false; }
                    repeat(2, 8, i -> {
                        line(p.getLocation().add(0, 1, 0), t.getLocation().add(0, 1, 0), Color.RED);
                        t.setVelocity(p.getLocation().toVector().subtract(t.getLocation().toVector()).multiply(0.22).setY(0.25));
                    });
                    sound(at, Sound.ENTITY_FISHING_BOBBER_RETRIEVE, 0.6f);
                } else if (slot == 1) {
                    LivingEntity t = looking(p, 30);
                    if (t == null) { p.sendActionBar(Component.text("Look at a target")); return false; }
                    ultimate(p, power);
                    hurt(p, t, 2);
                    plugin.disable(t, 8);
                    effect(t, PotionEffectType.NAUSEA, 5, 1);
                    effect(t, PotionEffectType.DARKNESS, 3, 1);
                    repeat(3, 30, i -> {
                        dust(t.getLocation().add(random.nextDouble() - 0.5, random.nextDouble() * 2, random.nextDouble() - 0.5), Color.LIME, 6, 0.1);
                        ring(t.getLocation().add(0, (i % 10) * 0.2, 0), 1, Color.RED);
                    });
                    sound(t.getLocation(), Sound.ENTITY_ELDER_GUARDIAN_CURSE, 1.4f);
                } else {
                    Location t = aim(p, 100);
                    repeat(5, 12, i -> {
                        line(t.clone().add(0, 40, 0), t, Color.RED);
                        ring(t, 6, Color.RED);
                        sound(t, Sound.BLOCK_NOTE_BLOCK_BIT, 0.6f + i * 0.1f);
                    });
                    later(60, () -> {
                        for (int y = 0; y < 30; y += 2) fx(t.clone().add(0, y, 0), Particle.EXPLOSION_EMITTER, 1, 0);
                        boom(p, t, 7, 8);
                    });
                }
            }
        }
        return true;
    }

    private void lifeSphere(Player p, Location mid) {
        Slime core = mid.getWorld().spawn(mid, Slime.class);
        core.setSize(2);
        core.setAI(false);
        core.setGravity(false);
        core.setPersistent(false);
        core.setGlowing(true);
        core.getAttribute(Attribute.MAX_HEALTH).setBaseValue(100);
        core.setHealth(100);
        core.setCustomNameVisible(true);
        spheres.put(core.getUniqueId(), p.getUniqueId());
        tempEntities.add(core);
        Set<LivingEntity> trapped = new HashSet<>(near(p, mid, 4));
        trapped.remove(core);
        Bukkit.getScheduler().runTaskTimer(plugin, new Consumer<org.bukkit.scheduler.BukkitTask>() {
            int ticks;
            @Override
            public void accept(org.bukkit.scheduler.BukkitTask task) {
                ticks += 2;
                if (core.isDead() || ticks > 400) {
                    spheres.remove(core.getUniqueId());
                    tempEntities.remove(core);
                    core.remove();
                    task.cancel();
                    return;
                }
                core.customName(Component.text("Life Sphere " + (int) Math.ceil(core.getHealth() / 2) + "❤"));
                if (ticks % 10 == 0)
                    for (int i = 0; i < 60; i++)
                        dust(mid.clone().add(Vector.getRandom().subtract(new Vector(0.5, 0.5, 0.5)).normalize().multiply(4)), Color.LIME, 1, 0);
                for (LivingEntity e : trapped) {
                    if (e.isDead() || !e.getWorld().equals(mid.getWorld())) continue;
                    if (e.getLocation().distance(mid) > 3.6)
                        e.setVelocity(mid.toVector().subtract(e.getLocation().toVector()).normalize().multiply(0.6));
                    if (ticks % 60 == 0) { hurt(p, e, 1); heal(p, 1); }
                }
            }
        }, 0L, 2L);
    }

    /** First three clicks throw a bomb, the fourth detonates. Cooldown starts on detonation. */
    private boolean tnt(Player p) {
        UUID id = p.getUniqueId();
        List<Bomb> list = bombs.computeIfAbsent(id, k -> new ArrayList<>());
        if (thrown.getOrDefault(id, 0) < 3) {
            thrown.merge(id, 1, Integer::sum);
            shoot(p, Material.TNT, hit -> {
                if (bombs.get(id) != list) return;
                Bomb b = new Bomb();
                b.display = display(hit, Material.TNT, 0.5f, false);
                list.add(b);
            });
            sound(p.getLocation(), Sound.ENTITY_TNT_PRIMED, 1.3f);
            p.sendActionBar(Component.text("Bomb " + thrown.get(id) + "/3"));
            return false;
        }
        for (Bomb b : list) {
            Location l = b.stuckTo != null && !b.stuckTo.isDead() ? b.stuckTo.getLocation().add(b.offset) : b.display.getLocation();
            boom(p, l, 3.5, 1);
            for (Entity e : l.getWorld().getNearbyEntities(l, 3.5, 3.5, 3.5))
                if (e.equals(p) || enemy(p, e)) push(e, l, 1.1, 0.9);
            b.display.remove();
            tempEntities.remove(b.display);
        }
        bombs.remove(id);
        thrown.remove(id);
        return true;
    }

    /** Called when one of our projectiles lands. */
    void landed(Player p, UUID projectile, Location where, Entity hit) {
        Consumer<Location> action = shots.remove(projectile);
        if (action == null) return;
        List<Bomb> list = p == null ? null : bombs.get(p.getUniqueId());
        int before = list == null ? 0 : list.size();
        action.accept(where);
        if (hit != null && list != null && list.size() > before) {
            Bomb b = list.getLast();
            b.stuckTo = hit;
            b.offset = where.toVector().subtract(hit.getLocation().toVector());
        }
    }

    /** Runs twice a second. */
    void tick() {
        for (List<Bomb> list : bombs.values())
            for (Bomb b : list)
                if (b.stuckTo != null && !b.stuckTo.isDead())
                    b.display.teleport(b.stuckTo.getLocation().add(b.offset));

        for (var entry : summons.entrySet()) {
            Player owner = Bukkit.getPlayer(entry.getValue());
            if (owner == null || !(Bukkit.getEntity(entry.getKey()) instanceof Mob mob)) continue;
            LivingEntity best = null;
            double score = Double.MAX_VALUE;
            for (LivingEntity e : near(owner, mob.getLocation(), 16)) {
                double s = e.getLocation().distanceSquared(mob.getLocation()) - (e instanceof Player ? 1000 : 0);
                if (s < score) { score = s; best = e; }
            }
            if (mob instanceof Warden w) {
                w.clearAnger(owner);
                if (best != null) w.setAnger(best, 150);
            }
            if (best != null) mob.setTarget(best);
            else if (owner.equals(mob.getTarget())) mob.setTarget(null);
        }

        for (Player p : Bukkit.getOnlinePlayers()) {
            if (plugin.power(p) != Power.OVERMIND || !p.isSneaking() || plugin.disabled(p)) continue;
            for (LivingEntity e : near(p, p.getLocation(), 24))
                for (double y = 0; y <= e.getHeight() + 0.5; y += 0.4)
                    p.spawnParticle(Particle.DUST, e.getLocation().add(0, y, 0), 2, 0.3, 0, 0.3, 0,
                            new Particle.DustOptions(Color.RED, 1f));
        }
    }

    void clear(Player p) {
        List<Bomb> list = bombs.remove(p.getUniqueId());
        if (list != null) list.forEach(b -> b.display.remove());
        thrown.remove(p.getUniqueId());
    }

    void cleanup() {
        tempEntities.forEach(Entity::remove);
        restore(new ArrayList<>(tempBlocks.keySet()));
    }
}
