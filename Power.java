package me.crowned.smp;

import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Color;

/** Names, colours and default cooldowns (seconds). Cooldowns can be changed in config.yml. */
public enum Power {
    NULL(NamedTextColor.DARK_GRAY, Color.fromRGB(40, 0, 60), "Null Skulls", 138, "Null Point", 180, "Blackout", 120, "10% disable, kill heals"),
    ENDER(NamedTextColor.DARK_PURPLE, Color.PURPLE, "Void Blast", 120, "Black Hole", 180, "Shadow Step", 120, "Escape when hit"),
    LIFE(NamedTextColor.GREEN, Color.LIME, "Drain", 120, "Cleanse", 180, "Life Sphere", 180, "Lifesteal every 4th hit"),
    SILENCE(NamedTextColor.DARK_AQUA, Color.TEAL, "Sonic Blast", 120, "Warden Cage", 300, "Summon Warden", 240, "Unnoticed, no blindness"),
    DEBUFF(NamedTextColor.DARK_GREEN, Color.GREEN, "Goo Spit", 120, "Heal Block", 198, "Toxic Gaze", 240, "Debuff immune"),
    AETHER(NamedTextColor.AQUA, Color.AQUA, "Sky Dash", 120, "Astral Nova", 180, "Heaven Sword", 120, "No fall damage"),
    RIFT(NamedTextColor.LIGHT_PURPLE, Color.FUCHSIA, "Rift Step", 120, "Singularity", 180, "Skybreaker", 120, "Rift Echo"),
    WEALTH(NamedTextColor.GOLD, Color.ORANGE, "Gold Pulse", 180, "Emerald Burst", 240, "Gold Rain", 120, "Fortune IV tools"),
    NECROMANCER(NamedTextColor.GRAY, Color.GRAY, "Grave Field", 120, "Unleash Souls", 240, "Raise Dead", 180, "Capture souls on kill"),
    ATTRIBUTE(NamedTextColor.RED, Color.RED, "Berserk", 180, "Titan", 180, "Overload", 300, "Resistance when hit"),
    TNT(NamedTextColor.RED, Color.MAROON, "Sticky TNT", 120, "Mega Bomb", 240, "Carpet Bomb", 180, "90% less blast damage"),
    LIGHTNING(NamedTextColor.YELLOW, Color.YELLOW, "Overcharge", 240, "Zap", 180, "Judgment", 120, "Shock every 5th hit"),
    GOLEM(NamedTextColor.WHITE, Color.SILVER, "Seismic Slam", 120, "Iron Fortress", 180, "Guardians", 240, "Tough skin, launch"),
    OVERMIND(NamedTextColor.RED, Color.RED, "Red Thread", 120, "System Hack", 120, "Orbital Strike", 1800, "Dodge, sneak reveals");

    public final NamedTextColor text;
    public final Color color;
    public final String[] names;
    public final int[] cooldowns;
    public final String passive;

    Power(NamedTextColor text, Color color, String a, int ca, String b, int cb, String c, int cc, String passive) {
        this.text = text;
        this.color = color;
        this.names = new String[]{a, b, c};
        this.cooldowns = new int[]{ca, cb, cc};
        this.passive = passive;
    }

    public static Power parse(String s) {
        if (s == null) return null;
        try { return valueOf(s.toUpperCase()); } catch (IllegalArgumentException e) { return null; }
    }
}
