package com.hubx.elementalweapons;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Snowball;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class ElementalWeaponsPlugin extends JavaPlugin implements Listener {
    private enum Element {
        WIND("Wind Sword", Material.DIAMOND_SWORD, Color.fromRGB(80, 235, 255), "Air Slash"),
        WATER("Water Trident", Material.TRIDENT, Color.fromRGB(65, 155, 255), "Ice Spikes"),
        EARTH("Earth Hammer", Material.MACE, Color.fromRGB(157, 112, 65), "Rock Bullets"),
        FIRE("Fire Axe", Material.NETHERITE_AXE, Color.fromRGB(255, 75, 25), "Fire Slash");

        final String displayName;
        final Material material;
        final Color color;
        final String rangedName;
        Element(String displayName, Material material, Color color, String rangedName) {
            this.displayName = displayName;
            this.material = material;
            this.color = color;
            this.rangedName = rangedName;
        }
    }

    private MagicCircles circles;
    private org.bukkit.NamespacedKey weaponKey;
    private org.bukkit.NamespacedKey projectileKey;
    private final Map<String, Long> cooldowns = new HashMap<>();
    private final Map<UUID, Set<PotionEffectType>> managedPassives = new HashMap<>();

    @Override
    public void onEnable() {
        weaponKey = new org.bukkit.NamespacedKey(this, "elemental_weapon");
        projectileKey = new org.bukkit.NamespacedKey(this, "elemental_projectile");
        getServer().getPluginManager().registerEvents(this, this);
        if (getCommand("elemental") != null) getCommand("elemental").setExecutor(this);
        saveDefaultConfig();
        circles = new MagicCircles(this, item -> {
            Element held = getElement(item);
            return held == null ? null : held.name().toLowerCase(java.util.Locale.ROOT);
        });
        getServer().getPluginManager().registerEvents(circles, this);
        startPassiveTask();
        getLogger().info("ElementalWeapons enabled for Paper 1.21.4");
    }

    @Override
    public void onDisable() {
        if (circles != null) circles.removeAll();
        managedPassives.clear();
        cooldowns.clear();
    }

    private ItemStack createWeapon(Element element) {
        ItemStack item = new ItemStack(element.material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(element.displayName, NamedTextColor.GOLD));
        meta.lore(java.util.List.of(
                Component.text("Element: " + element.name(), NamedTextColor.GRAY),
                Component.text("Right-click: Special ability", NamedTextColor.YELLOW),
                Component.text("Shift + Right-click: " + element.rangedName, NamedTextColor.AQUA)
        ));
        meta.getPersistentDataContainer().set(weaponKey, PersistentDataType.STRING, element.name());
        // Connect the server-created weapon to the matching 1.21.4 resource-pack item model.
        String modelPath = switch (element) {
            case WIND -> "wind_sword";
            case WATER -> "water_trident";
            case EARTH -> "earth_hammer";
            case FIRE -> "fire_axe";
        };
        meta.setItemModel(new org.bukkit.NamespacedKey("elementalweapons", modelPath));
        item.setItemMeta(meta);
        return item;
    }

    private Element getElement(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        String raw = item.getItemMeta().getPersistentDataContainer().get(weaponKey, PersistentDataType.STRING);
        if (raw == null) return null;
        try { return Element.valueOf(raw); } catch (IllegalArgumentException ignored) { return null; }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            sender.sendMessage(Component.text("Elemental Weapons commands:", NamedTextColor.GOLD));
            sender.sendMessage(Component.text("/elemental give <player> <wind|water|earth|fire>", NamedTextColor.YELLOW));
            sender.sendMessage(Component.text("Right-click = special ability | Shift + right-click = ranged attack", NamedTextColor.AQUA));
            return true;
        }
        if (args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("elementalweapons.admin")) {
                sender.sendMessage(Component.text("You do not have permission.", NamedTextColor.RED));
                return true;
            }
            reloadConfig();
            sender.sendMessage(Component.text("Elemental Weapons config reloaded.", NamedTextColor.GREEN));
            return true;
        }
        if (!args[0].equalsIgnoreCase("give") || args.length < 3) return false;
        if (!sender.hasPermission("elementalweapons.admin")) {
            sender.sendMessage(Component.text("You do not have permission.", NamedTextColor.RED));
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage(Component.text("That player is not online.", NamedTextColor.RED));
            return true;
        }
        Element element;
        try { element = Element.valueOf(args[2].toUpperCase()); }
        catch (IllegalArgumentException ex) {
            sender.sendMessage(Component.text("Choose wind, water, earth, or fire.", NamedTextColor.RED));
            return true;
        }
        target.getInventory().addItem(createWeapon(element)).values().forEach(leftover -> target.getWorld().dropItemNaturally(target.getLocation(), leftover));
        sender.sendMessage(Component.text("Gave " + element.displayName + " to " + target.getName() + ".", NamedTextColor.GREEN));
        return true;
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        Action action = event.getAction();
        if (event.getHand() != EquipmentSlot.HAND) return;
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) return;
        Player player = event.getPlayer();
        Element element = getElement(player.getInventory().getItemInMainHand());
        if (element == null) return;
        event.setCancelled(true);
        if (player.isSneaking()) launchRanged(player, element);
        else useSpecial(player, element);
    }

    private void useSpecial(Player player, Element element) {
        String ability = element.name() + ":special";
        if (!ready(player, ability, getConfig().getLong("cooldowns.special-ms", 6500))) return;
        circles.ability(player, element.name().toLowerCase(java.util.Locale.ROOT), "special");
        switch (element) {
            case WIND -> windDash(player, element);
            case EARTH -> rockSlide(player, element);
            case FIRE -> flameLeap(player, element);
            case WATER -> waterRiptide(player, element);
        }
    }

    private void launchRanged(Player player, Element element) {
        String ability = element.name() + ":ranged";
        if (!ready(player, ability, getConfig().getLong("cooldowns.projectile-ms", 3000))) return;
        circles.ability(player, element.name().toLowerCase(java.util.Locale.ROOT), "projectile");
        player.getWorld().playSound(player.getLocation(), Sound.ENTITY_ILLUSIONER_CAST_SPELL, 0.8f, 1.15f);
        int count = element == Element.WATER || element == Element.EARTH ? 3 : 1;
        for (int i = 0; i < count; i++) {
            Snowball projectile = player.launchProjectile(Snowball.class);
            Vector direction = player.getLocation().getDirection().normalize();
            if (count > 1) {
                double spread = (i - (count - 1) / 2.0) * 0.12;
                direction.rotateAroundY(spread);
            }
            projectile.setVelocity(direction.multiply(element == Element.FIRE ? 2.0 : 1.75));
            projectile.setShooter(player);
            projectile.getPersistentDataContainer().set(projectileKey, PersistentDataType.STRING, element.name());
            startProjectileTrail(projectile, element);
        }
    }

    private boolean ready(Player player, String key, long cooldownMillis) {
        String id = player.getUniqueId() + ":" + key;
        long now = System.currentTimeMillis();
        long until = cooldowns.getOrDefault(id, 0L);
        if (until > now) {
            player.sendActionBar(Component.text("Ability ready in " + String.format("%.1f", (until - now) / 1000.0) + "s", NamedTextColor.RED));
            return false;
        }
        cooldowns.put(id, now + cooldownMillis);
        return true;
    }

    private void windDash(Player player, Element element) {
        Vector direction = player.getLocation().getDirection().normalize();
        player.setVelocity(direction.multiply(1.65).setY(Math.max(0.35, direction.getY() * 1.1)));
        player.setFallDistance(0);
        player.getWorld().playSound(player.getLocation(), Sound.ENTITY_PHANTOM_FLAP, 1.0f, 1.5f);
        movementTrail(player, element, 16, Particle.CLOUD);
    }

    private void rockSlide(Player player, Element element) {
        player.getWorld().playSound(player.getLocation(), Sound.BLOCK_STONE_BREAK, 1.0f, 0.7f);
        BlockData stone = Material.COBBLESTONE.createBlockData();
        Vector direction = player.getLocation().getDirection().setY(0).normalize();
        if (direction.lengthSquared() < 0.01) direction = player.getLocation().getDirection().setY(0).normalize();
        Vector finalDirection = direction;
        new BukkitRunnable() {
            int age = 0;
            @Override public void run() {
                if (!player.isOnline() || !player.isValid() || age++ >= 34 || !player.isOnGround()) { cancel(); return; }
                player.setVelocity(finalDirection.clone().multiply(1.12).setY(0.08));
                player.setFallDistance(0);
                Location base = player.getLocation().clone().add(0, -0.85, 0);
                for (int x = -2; x <= 2; x++) for (int z = -1; z <= 1; z++) {
                    if (Math.random() < 0.78) player.getWorld().spawnParticle(Particle.BLOCK, base.clone().add(x * 0.28, 0, z * 0.28), 2, 0.05, 0.025, 0.05, stone);
                }
                player.getWorld().spawnParticle(Particle.CLOUD, base, 5, 0.45, 0.08, 0.45, 0.02);
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private void flameLeap(Player player, Element element) {
        Vector forward = player.getLocation().getDirection().setY(0).normalize().multiply(0.78);
        player.setVelocity(forward.setY(1.18));
        player.setFallDistance(0);
        player.getWorld().playSound(player.getLocation(), Sound.ITEM_FIRECHARGE_USE, 1.0f, 0.85f);
        movementTrail(player, element, 22, Particle.FLAME);
    }

    private void waterRiptide(Player player, Element element) {
        Vector direction = player.getLocation().getDirection().normalize();
        player.setVelocity(direction.multiply(1.75).setY(Math.max(0.25, direction.getY() * 1.25)));
        player.setFallDistance(0);
        player.getWorld().playSound(player.getLocation(), Sound.ITEM_TRIDENT_RIPTIDE_3, 1.0f, 1.0f);
        movementTrail(player, element, 24, Particle.SPLASH);
        new BukkitRunnable() {
            int age = 0;
            @Override public void run() {
                if (!player.isOnline() || age++ >= 45) { cancel(); return; }
                Location loc = player.getLocation().clone().add(0, 1, 0);
                player.getWorld().spawnParticle(Particle.FALLING_WATER, loc, 7, 0.8, 0.7, 0.8, 0.02);
                if (age % 5 == 0) player.getWorld().spawnParticle(Particle.SPLASH, loc, 12, 0.7, 0.5, 0.7, 0.08);
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private void movementTrail(Player player, Element element, int ticks, Particle particle) {
        new BukkitRunnable() {
            int age = 0;
            @Override public void run() {
                if (!player.isOnline() || age++ >= ticks) { cancel(); return; }
                Location loc = player.getLocation();
                player.getWorld().spawnParticle(particle, loc.clone().add(0, 0.8, 0), 8, 0.35, 0.5, 0.35, 0.04);
                dust(loc.clone().add(0, 0.45, 0), element.color, 1.15f);
                if (element == Element.FIRE) {
                    player.getWorld().spawnParticle(Particle.FLAME, loc.clone().add(-0.22, 0.15, 0), 3, 0.08, 0.12, 0.08, 0.01);
                    player.getWorld().spawnParticle(Particle.FLAME, loc.clone().add(0.22, 0.15, 0), 3, 0.08, 0.12, 0.08, 0.01);
                }
                if (element == Element.WATER) player.getWorld().spawnParticle(Particle.BUBBLE, loc.clone().add(0, 0.8, 0), 4, 0.4, 0.6, 0.4, 0.02);
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private void startProjectileTrail(Projectile projectile, Element element) {
        new BukkitRunnable() {
            @Override public void run() {
                if (!projectile.isValid() || projectile.isDead()) { cancel(); return; }
                Location loc = projectile.getLocation();
                dust(loc, element.color, 1.1f);
                switch (element) {
                    case WIND -> projectile.getWorld().spawnParticle(Particle.CLOUD, loc, 3, 0.08, 0.08, 0.08, 0.01);
                    case WATER -> projectile.getWorld().spawnParticle(Particle.SNOWFLAKE, loc, 4, 0.08, 0.08, 0.08, 0.01);
                    case EARTH -> projectile.getWorld().spawnParticle(Particle.BLOCK, loc, 4, 0.08, 0.08, 0.08, Material.STONE.createBlockData());
                    case FIRE -> projectile.getWorld().spawnParticle(Particle.FLAME, loc, 4, 0.08, 0.08, 0.08, 0.01);
                }
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    @EventHandler
    public void onProjectileHit(ProjectileHitEvent event) {
        Projectile projectile = event.getEntity();
        String raw = projectile.getPersistentDataContainer().get(projectileKey, PersistentDataType.STRING);
        if (raw == null) return;
        Element element;
        try { element = Element.valueOf(raw); } catch (IllegalArgumentException ex) { return; }
        Location hit = projectile.getLocation();
        switch (element) {
            case WIND -> hit.getWorld().spawnParticle(Particle.CLOUD, hit, 25, 0.35, 0.35, 0.35, 0.08);
            case WATER -> hit.getWorld().spawnParticle(Particle.SNOWFLAKE, hit, 28, 0.35, 0.35, 0.35, 0.08);
            case EARTH -> hit.getWorld().spawnParticle(Particle.BLOCK, hit, 28, 0.35, 0.35, 0.35, Material.STONE.createBlockData());
            case FIRE -> hit.getWorld().spawnParticle(Particle.FLAME, hit, 25, 0.3, 0.3, 0.3, 0.04);
        }
        if (event.getHitEntity() instanceof org.bukkit.entity.LivingEntity target) {
            target.damage(getConfig().getDouble("damage." + element.name().toLowerCase(java.util.Locale.ROOT) + "-projectile", element == Element.EARTH ? 5.0 : 4.0), projectile.getShooter() instanceof Entity shooter ? shooter : null);
            applyHitEffect(target, projectile.getShooter() instanceof Player p ? p : null, element);
        }
        projectile.remove();
    }

    @EventHandler
    public void onWeaponHit(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof org.bukkit.entity.LivingEntity target)) return;
        Player attacker = null;
        Element element = null;
        if (event.getDamager() instanceof Player player) {
            attacker = player;
            element = getElement(player.getInventory().getItemInMainHand());
        }
        if (attacker == null || element == null) return;
        applyHitEffect(target, attacker, element);
    }

    private void applyHitEffect(org.bukkit.entity.LivingEntity target, Player attacker, Element element) {
        switch (element) {
            case WIND -> {
                if (attacker != null) {
                    Vector push = target.getLocation().toVector().subtract(attacker.getLocation().toVector()).setY(0).normalize();
                    if (push.lengthSquared() < 0.01) push = attacker.getLocation().getDirection().setY(0).normalize();
                    target.setVelocity(push.multiply(2.05).setY(0.38));
                }
                target.getWorld().spawnParticle(Particle.CLOUD, target.getLocation().add(0, 1, 0), 18, 0.4, 0.4, 0.4, 0.08);
            }
            case WATER -> target.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 60, 1, false, true, true));
            case FIRE -> target.setFireTicks(Math.max(target.getFireTicks(), 100));
            case EARTH -> target.addPotionEffect(new PotionEffect(PotionEffectType.WEAKNESS, 100, 0, false, true, true));
        }
    }

    private void startPassiveTask() {
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            for (Player player : Bukkit.getOnlinePlayers()) {
                Element held = getElement(player.getInventory().getItemInMainHand());
                Set<PotionEffectType> applied = managedPassives.computeIfAbsent(player.getUniqueId(), ignored -> new HashSet<>());
                if (held == null) {
                    for (PotionEffectType type : new HashSet<>(applied)) {
                        PotionEffect current = player.getPotionEffect(type);
                        if (current != null && current.getDuration() <= 35) player.removePotionEffect(type);
                    }
                    applied.clear();
                    continue;
                }
                Map<PotionEffectType, Integer> effects = passiveEffects(held);
                for (Map.Entry<PotionEffectType, Integer> entry : effects.entrySet()) {
                    PotionEffect current = player.getPotionEffect(entry.getKey());
                    if (current == null || current.getAmplifier() <= entry.getValue()) {
                        player.addPotionEffect(new PotionEffect(entry.getKey(), 45, entry.getValue(), true, false, true));
                        applied.add(entry.getKey());
                    }
                }
                for (PotionEffectType old : new HashSet<>(applied)) {
                    if (!effects.containsKey(old)) {
                        PotionEffect current = player.getPotionEffect(old);
                        if (current != null && current.getDuration() <= 35) player.removePotionEffect(old);
                        applied.remove(old);
                    }
                }
            }
        }, 1L, 10L);
    }

    private Map<PotionEffectType, Integer> passiveEffects(Element element) {
        Map<PotionEffectType, Integer> map = new HashMap<>();
        switch (element) {
            case WIND -> { map.put(PotionEffectType.SPEED, 1); map.put(PotionEffectType.SLOW_FALLING, 0); }
            case EARTH -> { map.put(PotionEffectType.STRENGTH, 1); map.put(PotionEffectType.HASTE, 1); }
            case WATER -> { map.put(PotionEffectType.WATER_BREATHING, 0); map.put(PotionEffectType.DOLPHINS_GRACE, 0); }
            case FIRE -> { map.put(PotionEffectType.FIRE_RESISTANCE, 0); map.put(PotionEffectType.NIGHT_VISION, 0); }
        }
        return map;
    }

    private void dust(Location location, Color color, float size) {
        location.getWorld().spawnParticle(Particle.DUST, location, 1, 0, 0, 0, 0,
                new Particle.DustOptions(color, size));
    }
}
