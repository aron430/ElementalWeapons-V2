package com.hubx.elementalweapons;

import org.bukkit.*;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.*;
import java.util.function.Function;

/** A flat seal centred on the player's feet that spins around its own vertical axis. */
final class MagicCircles implements Listener {
    private static final class Seal {
        ItemDisplay display;
        String element;
        String abilityElement;
        int abilityTicks;
        int age;
        int stillTicks;
        float grow;
        float angle;
        Location last;
    }

    private final JavaPlugin plugin;
    private final Function<ItemStack, String> heldElement;
    private final Map<UUID, Seal> seals = new HashMap<>();

    MagicCircles(JavaPlugin plugin, Function<ItemStack, String> heldElement) {
        this.plugin = plugin;
        this.heldElement = heldElement;
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
    }

    /** source is "projectile" or "special". */
    void ability(Player player, String element, String source) {
        FileConfiguration config = plugin.getConfig();
        if (!config.getBoolean("magic-circle.show-on-" + source, false)) return;
        Seal seal = seals.computeIfAbsent(player.getUniqueId(), id -> new Seal());
        seal.abilityElement = element;
        seal.abilityTicks = Math.max(1, config.getInt("magic-circle.ability-duration-ticks", 30));
        seal.grow = 0f; // replay the activation animation
    }

    private void tick() {
        FileConfiguration config = plugin.getConfig();
        boolean enabled = config.getBoolean("magic-circle.enabled", true);
        boolean standing = config.getBoolean("magic-circle.show-while-standing", false);
        boolean moving = config.getBoolean("magic-circle.show-while-moving", false);
        for (Player player : Bukkit.getOnlinePlayers()) {
            Seal seal = seals.get(player.getUniqueId());
            String held = (standing || moving) ? heldElement.apply(player.getInventory().getItemInMainHand()) : null;
            if (seal == null) {
                if (held == null) continue;
                seal = new Seal();
                seals.put(player.getUniqueId(), seal);
            }
            Location now = player.getLocation();
            boolean stepped = seal.last != null && seal.last.getWorld() == now.getWorld()
                    && seal.last.distanceSquared(now) > 0.0025;
            seal.stillTicks = stepped ? 0 : seal.stillTicks + 1;
            seal.last = now.clone();
            boolean isMoving = seal.stillTicks < 5;

            String wanted = null;
            if (enabled && !player.isDead() && player.getGameMode() != GameMode.SPECTATOR) {
                if (seal.abilityTicks > 0) wanted = seal.abilityElement;
                else if (held != null && (isMoving ? moving : standing)) wanted = held;
            }
            if (seal.abilityTicks > 0) seal.abilityTicks--;

            if (wanted != null) {
                seal.grow = Math.min(1f, seal.grow + 1f / Math.max(1, config.getInt("magic-circle.activation-ticks", 8)));
                if (seal.display == null || !seal.display.isValid()
                        || seal.display.getWorld() != now.getWorld() || !wanted.equals(seal.element)) {
                    spawn(player, seal, wanted);
                }
            } else {
                seal.grow -= 1f / Math.max(1, config.getInt("magic-circle.deactivation-ticks", 6));
                if (seal.grow <= 0f || !enabled || player.isDead()) {
                    remove(seal);
                    if (held == null) seals.remove(player.getUniqueId());
                    continue;
                }
            }
            if (seal.display != null) update(player, seal);
        }
    }

    private float size() {
        return switch (plugin.getConfig().getString("magic-circle.size", "medium").toLowerCase(Locale.ROOT)) {
            case "small" -> 2.0f;
            case "large" -> 4.0f;
            case "custom" -> (float) plugin.getConfig().getDouble("magic-circle.custom-size", 3.0);
            default -> 3.0f;
        };
    }

    private Location center(Player player) {
        Location location = player.getLocation().add(0, plugin.getConfig().getDouble("magic-circle.height-offset", 0.05), 0);
        location.setYaw(0f);
        location.setPitch(0f);
        return location;
    }

    private Transformation shape(float size, float angle) {
        // Lay the flat model down first, then spin it about the world's vertical axis.
        return new Transformation(new Vector3f(),
                new Quaternionf().rotateY(angle).rotateX((float) (Math.PI / 2.0)),
                new Vector3f(size, size, size), new Quaternionf());
    }

    private void spawn(Player player, Seal seal, String element) {
        if (seal.display != null) seal.display.remove();
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        meta.setItemModel(new NamespacedKey("elementalweapons", element + "_circle"));
        item.setItemMeta(meta);
        int glow = Math.max(0, Math.min(15, plugin.getConfig().getInt("magic-circle.glow", 15)));
        seal.element = element;
        seal.display = player.getWorld().spawn(center(player), ItemDisplay.class, display -> {
            display.setItemStack(item);
            display.setBillboard(Display.Billboard.FIXED);
            display.setShadowStrength(0f);
            display.setBrightness(new Display.Brightness(glow, glow));
            display.setPersistent(false);
            display.setTeleportDuration(1);
            display.setTransformation(shape(0.1f, seal.angle));
        });
    }

    private void update(Player player, Seal seal) {
        FileConfiguration config = plugin.getConfig();
        float direction = config.getString("magic-circle.direction", "clockwise").equalsIgnoreCase("clockwise") ? -1f : 1f;
        seal.angle += direction * (float) Math.toRadians(config.getDouble("magic-circle.degrees-per-tick", 6.0));
        float eased = 1f - (1f - seal.grow) * (1f - seal.grow);
        float size = Math.max(0.1f, size() * eased);

        Location center = center(player);
        seal.display.teleport(center);
        seal.display.setInterpolationDelay(0);
        seal.display.setInterpolationDuration(1);
        seal.display.setTransformation(shape(size, seal.angle));

        if (++seal.age % 3 != 0) return;
        int points = Math.max(0, Math.min(72, config.getInt("magic-circle.particle-points", 24)));
        Color color = switch (seal.element) {
            case "wind" -> Color.fromRGB(80, 235, 255);
            case "water" -> Color.fromRGB(65, 155, 255);
            case "earth" -> Color.fromRGB(230, 170, 60);
            default -> Color.fromRGB(255, 75, 25);
        };
        for (int i = 0; i < points; i++) {
            double a = Math.PI * 2 * i / points - seal.angle;
            if (config.getBoolean("magic-circle.outer-ring", true)) dust(center, a, size * 0.49, color);
            if (config.getBoolean("magic-circle.inner-ring", false)) dust(center, a, size * 0.25, color);
            if (i % 6 == 0 && config.getBoolean("magic-circle.rune-particles", false)) {
                center.getWorld().spawnParticle(Particle.ENCHANT,
                        center.clone().add(Math.cos(a) * size * 0.37, 0.05, Math.sin(a) * size * 0.37), 1, 0, 0, 0, 0);
            }
        }
    }

    private void dust(Location center, double angle, double radius, Color color) {
        center.getWorld().spawnParticle(Particle.DUST,
                center.clone().add(Math.cos(angle) * radius, 0.03, Math.sin(angle) * radius),
                1, 0, 0, 0, 0, new Particle.DustOptions(color, 0.6f));
    }

    private void remove(Seal seal) {
        if (seal.display != null) seal.display.remove();
        seal.display = null;
        seal.grow = 0f;
    }

    void removeAll() {
        seals.values().forEach(this::remove);
        seals.clear();
    }

    private void forget(Player player) {
        Seal seal = seals.remove(player.getUniqueId());
        if (seal != null) remove(seal);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) { forget(event.getPlayer()); }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) { forget(event.getEntity()); }
}
