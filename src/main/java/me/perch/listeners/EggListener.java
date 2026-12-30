package me.perch.listeners;

import me.perch.Eggs;
import me.perch.manager.ConfigManager;
import me.perch.manager.EggManager;
import me.ryanhamshire.GriefPrevention.Claim;
import me.ryanhamshire.GriefPrevention.GriefPrevention;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerEggThrowEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SpawnEggMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

public class EggListener implements Listener {

    private final Eggs plugin;
    private final NamespacedKey keyProjectileCaptureStack;
    private final Set<UUID> caughtPlayers = new HashSet<>();
    private final Set<UUID> entitiesBeingCaught = new HashSet<>();
    private final Set<UUID> processedEggs = new HashSet<>();
    private final Set<UUID> recentItemFrameClick = new HashSet<>();

    public EggListener(Eggs plugin) {
        this.plugin = plugin;
        this.keyProjectileCaptureStack = new NamespacedKey("percheggs", "projectile_capture_stack");
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (event.getInventory().getHolder() instanceof Entity holder
                && entitiesBeingCaught.contains(holder.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onEggHatchAttempt(PlayerEggThrowEvent event) {
        Egg egg = event.getEgg();
        EggManager em = plugin.getEggManager();
        if (egg.getPersistentDataContainer().has(em.getKeyProjectileUses(), PersistentDataType.INTEGER)) {
            event.setHatching(false);
            event.setNumHatches((byte) 0);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockDispense(BlockDispenseEvent event) {
        if (plugin.getEggManager().isPerchEgg(event.getItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onEntityCombust(EntityCombustEvent event) {
        if (entitiesBeingCaught.contains(event.getEntity().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler
    public void onEntityExplode(EntityExplodeEvent event) {
        if (entitiesBeingCaught.contains(event.getEntity().getUniqueId())) {
            event.setCancelled(true);
            event.blockList().clear();
        }
    }

    @EventHandler
    public void onEntityTarget(EntityTargetEvent event) {
        if (entitiesBeingCaught.contains(event.getEntity().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityDamage(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof org.bukkit.entity.Egg egg) {
            EggManager em = plugin.getEggManager();
            if (egg.getPersistentDataContainer().has(em.getKeyProjectileUses(), PersistentDataType.INTEGER)) {
                event.setCancelled(true);
                return;
            }
        }
        if (entitiesBeingCaught.contains(event.getDamager().getUniqueId())) event.setCancelled(true);
    }

    private ItemStack getHandItem(Player player, EquipmentSlot hand) {
        return (hand == EquipmentSlot.OFF_HAND)
                ? player.getInventory().getItemInOffHand()
                : player.getInventory().getItemInMainHand();
    }

    private void setHandItem(Player player, EquipmentSlot hand, ItemStack item) {
        if (hand == EquipmentSlot.OFF_HAND) {
            player.getInventory().setItemInOffHand(item);
        } else {
            player.getInventory().setItemInMainHand(item);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent event) {
        EquipmentSlot hand = event.getHand();
        if (hand != EquipmentSlot.HAND && hand != EquipmentSlot.OFF_HAND) return;

        Player player = event.getPlayer();
        if (recentItemFrameClick.contains(player.getUniqueId())) return;
        if (caughtPlayers.contains(player.getUniqueId())) {
            event.setCancelled(true);
            return;
        }

        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;

        ItemStack item = event.getItem();
        EggManager em = plugin.getEggManager();

        if (item == null || !em.isPerchEgg(item)) return;

        if (item.getType() != plugin.getConfigManager().getEggMaterial()) {
            if (event.getAction() == Action.RIGHT_CLICK_BLOCK && event.getClickedBlock() != null) {
                Material clickedType = event.getClickedBlock().getType();
                boolean shouldUseBlock = clickedType.isInteractable()
                        && !Tag.FENCES.isTagged(clickedType)
                        && clickedType != Material.SWEET_BERRY_BUSH;
                if (!player.isSneaking() && shouldUseBlock) return;
                handleFilledEggPlacement(event, player, item, hand, em);
            } else {
                event.setCancelled(true);
                event.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
            }
            return;
        }

        if (event.getAction() == Action.RIGHT_CLICK_BLOCK && !player.isSneaking()) {
            if (event.getClickedBlock() != null && event.getClickedBlock().getState() instanceof InventoryHolder) return;
        }

        event.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
        event.setCancelled(true);

        if (!player.hasPermission("percheggs.use")) {
            player.sendMessage(plugin.getConfigManager().getMessage("messages.no-permission"));
            return;
        }

        int uses = 1;
        if (item.getItemMeta().getPersistentDataContainer().has(em.getKeyUses(), PersistentDataType.INTEGER)) {
            uses = item.getItemMeta().getPersistentDataContainer().get(em.getKeyUses(), PersistentDataType.INTEGER);
        }

        boolean captureStack = !player.isSneaking();

        org.bukkit.entity.Egg eggEntity = player.launchProjectile(org.bukkit.entity.Egg.class);
        eggEntity.getPersistentDataContainer().set(em.getKeyProjectileUses(), PersistentDataType.INTEGER, uses);
        eggEntity.getPersistentDataContainer().set(
                keyProjectileCaptureStack,
                PersistentDataType.BYTE,
                (byte) (captureStack ? 1 : 0)
        );

        player.playSound(player.getLocation(), Sound.ENTITY_EGG_THROW, 0.5f, 1.2f);

        if (player.getGameMode() != org.bukkit.GameMode.CREATIVE) {
            if (item.getAmount() > 1) {
                item.setAmount(item.getAmount() - 1);
            } else {
                setHandItem(player, hand, null);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onProjectileHit(ProjectileHitEvent event) {
        if (!(event.getEntity() instanceof org.bukkit.entity.Egg egg)) return;

        EggManager em = plugin.getEggManager();
        if (!egg.getPersistentDataContainer().has(em.getKeyProjectileUses(), PersistentDataType.INTEGER)) return;

        if (processedEggs.contains(egg.getUniqueId())) return;
        processedEggs.add(egg.getUniqueId());

        new BukkitRunnable() {
            @Override public void run() { processedEggs.remove(egg.getUniqueId()); }
        }.runTaskLater(plugin, 100L);

        int uses = egg.getPersistentDataContainer().get(em.getKeyProjectileUses(), PersistentDataType.INTEGER);
        boolean captureStack = true;
        Byte stackFlag = egg.getPersistentDataContainer().get(keyProjectileCaptureStack, PersistentDataType.BYTE);
        if (stackFlag != null) {
            captureStack = stackFlag == 1;
        }

        Player shooter = (egg.getShooter() instanceof Player) ? (Player) egg.getShooter() : null;

        boolean catchStarted = false;

        if (!event.isCancelled() && event.getHitEntity() instanceof LivingEntity target && !(target instanceof Player) && shooter != null) {
            catchStarted = attemptCatchSequence(shooter, target, uses, null, em, plugin.getConfigManager(), captureStack);
        }

        if (catchStarted) {
            egg.remove();
            return;
        }

        Location dropLoc = egg.getLocation();

        if (shooter != null) {
            boolean gpRefundExpected = isPermissionDenied(shooter, dropLoc, false);

            if (shooter.getGameMode() != org.bukkit.GameMode.CREATIVE) {
                int vanillaEggCountBefore = countVanillaEggs(shooter);
                ItemStack refundItem = em.createPerchEgg(uses);
                giveOrDrop(shooter, refundItem);
                shooter.playSound(shooter.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.5f, 1.5f);

                if (gpRefundExpected) removeOneAddedVanillaEgg(shooter, vanillaEggCountBefore);
            }
        } else {
            ItemStack refundItem = em.createPerchEgg(uses);
            dropLoc.getWorld().dropItem(dropLoc, refundItem);
        }

        egg.remove();
    }

    private int countVanillaEggs(Player player) {
        int total = 0;
        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack item = inv.getItem(i);
            if (item != null && item.getType() == Material.EGG && !plugin.getEggManager().isPerchEgg(item)) {
                total += item.getAmount();
            }
        }
        return total;
    }

    private void removeOneAddedVanillaEgg(Player player, int beforeCount) {
        new BukkitRunnable() {
            @Override
            public void run() {
                if (!player.isOnline()) return;
                // Only remove 1 vanilla egg if GP actually injected a new one after hit
                if (countVanillaEggs(player) <= beforeCount) return;
                Inventory inv = player.getInventory();
                for (int i = 0; i < inv.getSize(); i++) {
                    ItemStack item = inv.getItem(i);
                    if (item != null && item.getType() == Material.EGG && !plugin.getEggManager().isPerchEgg(item)) {
                        if (item.getAmount() > 1) {
                            item.setAmount(item.getAmount() - 1);
                        } else {
                            inv.setItem(i, null);
                        }
                        break;
                    }
                }
            }
        }.runTaskLater(plugin, 1L);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onMobClickCatch(PlayerInteractEntityEvent event) {
        EquipmentSlot hand = event.getHand();
        if (hand != EquipmentSlot.HAND && hand != EquipmentSlot.OFF_HAND) return;

        Player player = event.getPlayer();
        Entity target = event.getRightClicked();

        if (target instanceof ItemFrame) {
            recentItemFrameClick.add(player.getUniqueId());
            Bukkit.getScheduler().runTaskLater(plugin, () -> recentItemFrameClick.remove(player.getUniqueId()), 2L);
            return;
        }

        if (caughtPlayers.contains(player.getUniqueId()) || entitiesBeingCaught.contains(target.getUniqueId())) {
            event.setCancelled(true);
            return;
        }

        ItemStack handItem = getHandItem(player, hand);
        EggManager em = plugin.getEggManager();
        ConfigManager cm = plugin.getConfigManager();

        if (em.isPerchEgg(handItem) && handItem.getType() != cm.getEggMaterial()) {
            event.setCancelled(true);
            return;
        }

        if (!em.isPerchEgg(handItem)) return;
        if (handItem.getType() != cm.getEggMaterial()) return;

        event.setCancelled(true);

        if (!(target instanceof LivingEntity livingTarget) || target instanceof Player) return;

        int uses = 1;
        if (handItem.getItemMeta().getPersistentDataContainer().has(em.getKeyUses(), PersistentDataType.INTEGER)) {
            uses = handItem.getItemMeta().getPersistentDataContainer().get(em.getKeyUses(), PersistentDataType.INTEGER);
        }

        boolean captureStack = !player.isSneaking();
        boolean success = attemptCatchSequence(player, livingTarget, uses, handItem, em, cm, captureStack);

        if (success) {
            LivingEntity resolvedTarget = livingTarget;
            List<LivingEntity> stackPassengers = new ArrayList<>();
            if (captureStack) {
                if (livingTarget.getVehicle() instanceof LivingEntity vehicle && !(vehicle instanceof Player)) {
                    resolvedTarget = vehicle;
                }
                for (Entity passenger : resolvedTarget.getPassengers()) {
                    if (passenger instanceof LivingEntity lp && !(lp instanceof Player)) {
                        stackPassengers.add(lp);
                    }
                }
            }
            boolean hasNonSteedPassenger = stackPassengers.stream().anyMatch(p -> !isFreeCaptureSteed(p));
            boolean freeCapture = isFreeCaptureSteed(resolvedTarget) && !hasNonSteedPassenger;
            if (!freeCapture) {
                if (uses <= 1) {
                    if (handItem.getAmount() > 1) handItem.setAmount(handItem.getAmount() - 1);
                    else setHandItem(player, hand, null);
                } else {
                    int newUses = uses - 1;
                    boolean splitStack = handItem.getAmount() > 1;
                    ItemStack usedEgg = splitStack ? handItem.clone() : handItem;

                    if (splitStack) {
                        usedEgg.setAmount(1);
                        handItem.setAmount(handItem.getAmount() - 1);
                    }

                    ItemMeta meta = usedEgg.getItemMeta();
                    meta.getPersistentDataContainer().set(em.getKeyUses(), PersistentDataType.INTEGER, newUses);
                    em.updateEggVisuals(meta, newUses);
                    usedEgg.setItemMeta(meta);

                    if (splitStack) giveOrDrop(player, usedEgg);
                }
            }
        }
    }

    private void handleFilledEggPlacement(PlayerInteractEvent event, Player player, ItemStack item, EquipmentSlot hand, EggManager em) {
        event.setCancelled(true);
        event.setUseItemInHand(org.bukkit.event.Event.Result.DENY);

        Block block = event.getClickedBlock();
        if (block == null) return;

        BlockFace face = event.getBlockFace();
        Location spawnLoc = block.getRelative(face).getLocation().add(0.5, 0, 0.5);
        spawnLoc.setYaw(player.getLocation().getYaw() + 180);

        // Check BOTH clicked block and target relative spawn block (prevents claim border bypass) + WG interact/mob-spawning
        if (isPermissionDenied(player, block.getLocation(), false)
                || isPermissionDenied(player, spawnLoc, true)) {
            player.sendMessage(plugin.getConfigManager().getMessage("messages.no-permission"));
            return;
        }

        if (item.getItemMeta() instanceof SpawnEggMeta meta) {
            EntitySnapshot snapshot = meta.getSpawnedEntity();
            if (snapshot == null) return;

            Entity spawned = null;
            try {
                spawned = spawnSnapshotAsEgg(snapshot, spawnLoc);
            } catch (Exception e) {
                e.printStackTrace();
            }

            if (spawned == null || !spawned.isValid()) {
                player.sendMessage(plugin.getConfigManager().getMessage("messages.no-permission"));
                return;
            }

            List<ItemStack> passengerEggs = em.getPassengerEggs(meta);
            for (ItemStack passengerEgg : passengerEggs) {
                if (passengerEgg != null && passengerEgg.getItemMeta() instanceof SpawnEggMeta passengerMeta) {
                    EntitySnapshot passengerSnapshot = passengerMeta.getSpawnedEntity();
                    if (passengerSnapshot != null) {
                        try {
                            Entity passenger = spawnSnapshotAsEgg(passengerSnapshot, spawnLoc);
                            if (passenger != null && passenger.isValid()) {
                                spawned.addPassenger(passenger);
                                if (passenger instanceof LivingEntity livingPassenger) {
                                    freezeEntity(livingPassenger, 30);
                                }
                            }
                        } catch (Exception e) {
                            plugin.getLogger().log(Level.WARNING, "Failed to spawn passenger from Mob Egg", e);
                        }
                    }
                }
            }

            String currentNameSerialized = "";
            if (meta.displayName() != null) currentNameSerialized = MiniMessage.miniMessage().serialize(meta.displayName());

            String originalNameSerialized = meta.getPersistentDataContainer().get(em.getKeyOriginalName(), PersistentDataType.STRING);

            if (originalNameSerialized != null && !currentNameSerialized.equals(originalNameSerialized)) {
                spawned.customName(meta.displayName());
                spawned.setCustomNameVisible(true);
            }

            if (player.getGameMode() != org.bukkit.GameMode.CREATIVE) {
                if (item.getAmount() > 1) {
                    item.setAmount(item.getAmount() - 1);
                } else {
                    setHandItem(player, hand, null);
                }
            }

            if (spawned instanceof LivingEntity livingSpawned) {
                freezeEntity(livingSpawned, 30);
                playSpawnAnimation(spawnLoc, livingSpawned);
            } else {
                playSpawnAnimation(spawnLoc, null);
            }
        }
    }

    private void closeViewersOf(Entity entity) {
        if (entity == null) return;
        org.bukkit.World entityWorld = entity.getWorld();
        for (Player online : Bukkit.getOnlinePlayers()) {
            // Only inspect viewers in the same world so parallel world ticking (Universe/Moonrise)
            // never touches another world's tick thread, and use getHolder(false) to avoid BlockState snapshots.
            if (!online.getWorld().equals(entityWorld)) continue;
            Inventory top = online.getOpenInventory().getTopInventory();
            if (top != null && top.getHolder(false) instanceof Entity holder && holder.getUniqueId().equals(entity.getUniqueId())) {
                online.closeInventory();
            }
        }
    }

    private boolean isNpcEntity(Entity entity) {
        return entity != null && entity.hasMetadata("NPC");
    }

    private boolean attemptCatchSequence(Player player, LivingEntity clickedTarget, int uses, ItemStack handItem, EggManager em, ConfigManager cm, boolean captureStack) {
        LivingEntity livingTarget = clickedTarget;
        List<LivingEntity> passengersToCatch = new ArrayList<>();

        if (captureStack) {
            if (clickedTarget.getVehicle() instanceof LivingEntity vehicle && !(vehicle instanceof Player)) {
                livingTarget = vehicle;
            }
        }

        // Never capture a mount while a Player is riding it
        for (Entity p : livingTarget.getPassengers()) {
            if (p instanceof Player) {
                player.sendMessage(cm.getMessage("messages.catch-fail-type"));
                return false;
            }
        }

        if (captureStack) {
            for (Entity passenger : livingTarget.getPassengers()) {
                if (passenger instanceof LivingEntity livingPassenger && !(passenger instanceof Player)) {
                    passengersToCatch.add(livingPassenger);
                }
            }
        }

        if (caughtPlayers.contains(player.getUniqueId()) || entitiesBeingCaught.contains(livingTarget.getUniqueId())) return false;
        for (LivingEntity p : passengersToCatch) {
            if (entitiesBeingCaught.contains(p.getUniqueId())) return false;
        }

        if (!player.hasPermission("percheggs.use")) {
            player.sendMessage(cm.getMessage("messages.no-permission"));
            return false;
        }

        if (isPermissionDenied(player, livingTarget.getLocation(), false)) {
            player.sendMessage(cm.getMessage("messages.no-permission"));
            return false;
        }

        if (isNpcEntity(livingTarget) || isBlacklisted(livingTarget, cm) || !em.canCreateSpawnEgg(livingTarget)) {
            player.sendMessage(cm.getMessage("messages.catch-fail-type"));
            return false;
        }
        for (LivingEntity p : passengersToCatch) {
            if (isNpcEntity(p) || isBlacklisted(p, cm) || !em.canCreateSpawnEgg(p)) {
                player.sendMessage(cm.getMessage("messages.catch-fail-type"));
                return false;
            }
        }

        if (!canCatchTamed(player, livingTarget)) {
            player.sendMessage(cm.getMessage("messages.catch-fail-type"));
            return false;
        }
        for (LivingEntity p : passengersToCatch) {
            if (!canCatchTamed(player, p)) {
                player.sendMessage(cm.getMessage("messages.catch-fail-type"));
                return false;
            }
        }

        if (!captureStack) {
            if (!livingTarget.getPassengers().isEmpty()) {
                livingTarget.eject();
            }

            if (livingTarget.getVehicle() != null) {
                livingTarget.leaveVehicle();
            }
        }

        // Lock entities & close any open mule/donkey/llama/villager inventories BEFORE starting pull
        // Entity snapshot is deliberately deferred to completeCatch() to prevent 60-tick chest dupes!
        caughtPlayers.add(player.getUniqueId());
        entitiesBeingCaught.add(livingTarget.getUniqueId());
        closeViewersOf(livingTarget);
        for (LivingEntity p : passengersToCatch) {
            entitiesBeingCaught.add(p.getUniqueId());
            closeViewersOf(p);
        }

        prepareEntityForCatch(livingTarget);
        freezeEntity(livingTarget, 60);

        for (LivingEntity p : passengersToCatch) {
            prepareEntityForCatch(p);
            freezeEntity(p, 60);
        }

        final LivingEntity finalLivingTarget = livingTarget;
        final List<LivingEntity> finalPassengers = List.copyOf(passengersToCatch);
        final boolean finalCaptureStack = captureStack;

        new BukkitRunnable() {
            int ticks = 0;
            final int maxTicks = 60;

            @Override
            public void run() {
                try {
                    if (!finalLivingTarget.isValid()
                            || !player.isOnline()
                            || !finalLivingTarget.getWorld().equals(player.getWorld())) {
                        if (player.isOnline() && handItem == null) {
                            ItemStack refund = em.createPerchEgg(uses);
                            giveOrDrop(player, refund);
                            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 1f, 0.5f);
                        }
                        cleanup();
                        this.cancel();
                        return;
                    }

                    // Keep viewers closed in case anything bypassed InventoryOpenEvent
                    closeViewersOf(finalLivingTarget);

                    Location mobLoc = finalLivingTarget.getLocation();
                    Location playerLoc = player.getLocation().add(0, 1.0, 0);
                    double distSq = mobLoc.distanceSquared(playerLoc);

                    if (distSq < 0.65 || ticks >= maxTicks) {
                        completeCatch(player, finalLivingTarget, finalPassengers, finalCaptureStack, em, uses, handItem != null);
                        cleanup();
                        this.cancel();
                        return;
                    }

                    Vector direction = playerLoc.toVector().subtract(mobLoc.toVector());
                    if (direction.lengthSquared() > 1.0e-6) {
                        direction.normalize();
                        double speed = Math.min(0.6, 0.2 + (ticks * 0.015));
                        finalLivingTarget.setVelocity(direction.multiply(speed));
                    }

                    player.getWorld().spawnParticle(Particle.END_ROD, mobLoc.add(0, 0.5, 0), 1, 0, 0, 0, 0);

                    if (ticks % 5 == 0) {
                        float pitch = 1.0f + (ticks * 0.02f);
                        player.playSound(mobLoc, Sound.ENTITY_CHICKEN_EGG, 0.1f, pitch);
                    }

                    ticks++;
                } catch (Throwable t) {
                    cleanup();
                    this.cancel();
                    plugin.getLogger().warning("Cancelled egg catch due to unexpected error: " + t.getMessage());
                }
            }

            private void cleanup() {
                caughtPlayers.remove(player.getUniqueId());
                entitiesBeingCaught.remove(finalLivingTarget.getUniqueId());
                for (LivingEntity p : finalPassengers) {
                    entitiesBeingCaught.remove(p.getUniqueId());
                    if (p.isValid()) p.setInvulnerable(false);
                }
                if (finalLivingTarget.isValid()) finalLivingTarget.setInvulnerable(false);
            }
        }.runTaskTimer(plugin, 0L, 1L);

        return true;
    }

    private boolean isBlacklisted(LivingEntity entity, ConfigManager cm) {
        String typeName = entity.getType().name();
        return cm.getBlacklist().stream().anyMatch(s -> s.equalsIgnoreCase(typeName));
    }

    private boolean canCatchTamed(Player player, LivingEntity entity) {
        if (entity instanceof Tameable tameable && tameable.isTamed()) {
            return tameable.getOwner() == null || tameable.getOwner().getUniqueId().equals(player.getUniqueId());
        }
        return true;
    }

    private void prepareEntityForCatch(LivingEntity entity) {
        entity.setInvulnerable(true);
        entity.setFireTicks(0);
        if (entity instanceof Mob mob) mob.setTarget(null);

        if (entity instanceof Creeper creeper) {
            creeper.setIgnited(false);
            creeper.setFuseTicks(0);
        }
    }

    private boolean isFreeCaptureSteed(LivingEntity entity) {
        if (entity == null) return false;
        if (entity instanceof AbstractHorse || entity instanceof Strider || entity instanceof AbstractNautilus) {
            return true;
        }
        String name = entity.getType().name();
        return name.equals("HAPPY_GHAST") || name.contains("HORSE") || name.contains("CAMEL") || name.contains("NAUTILUS");
    }

    private void completeCatch(Player player, LivingEntity livingTarget, List<LivingEntity> passengersToCatch, boolean captureStack, EggManager em, int originalUses, boolean wasHandInteraction) {
        Location catchLocation = livingTarget.getLocation().add(0, 0.5, 0);

        // Close inventories and remove freeze/invulnerable effects cleanly BEFORE taking the final snapshot
        closeViewersOf(livingTarget);
        unfreezeEntity(livingTarget);
        livingTarget.setInvulnerable(false);

        List<LivingEntity> validPassengers = new ArrayList<>();
        if (captureStack) {
            for (LivingEntity p : passengersToCatch) {
                if (p != null && p.isValid() && !isNpcEntity(p)) {
                    closeViewersOf(p);
                    unfreezeEntity(p);
                    p.setInvulnerable(false);
                    validPassengers.add(p);
                }
            }
        }

        // Eject passengers prior to snapshotting so neither vehicle nor passengers bake stale vehicle links
        if (!livingTarget.getPassengers().isEmpty()) {
            livingTarget.eject();
        }
        if (livingTarget.getVehicle() != null) {
            livingTarget.leaveVehicle();
        }
        for (LivingEntity p : validPassengers) {
            if (p.getVehicle() != null) p.leaveVehicle();
        }

        // Snapshot live state AT COMPLETION (prevents donkey/mule/llama chest dupe!)
        ItemStack spawnEgg = validPassengers.isEmpty()
                ? em.createFilledSpawnEgg(livingTarget)
                : em.createFilledSpawnEggWithPassengers(livingTarget, validPassengers);

        if (spawnEgg == null) {
            // Re-attach passengers and abort safely without deleting the mob
            for (LivingEntity p : validPassengers) {
                if (p.isValid()) livingTarget.addPassenger(p);
            }
            if (!wasHandInteraction) {
                giveOrDrop(player, em.createPerchEgg(originalUses));
            }
            return;
        }

        for (LivingEntity p : validPassengers) {
            if (p.isValid()) p.remove();
        }
        livingTarget.remove();

        catchLocation.getWorld().spawnParticle(Particle.CLOUD, catchLocation, 10, 0.3, 0.3, 0.3, 0.1);
        catchLocation.getWorld().playSound(catchLocation, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.1f, 1.0f);

        giveOrDrop(player, spawnEgg);

        boolean freeCapture = isFreeCaptureSteed(livingTarget)
                && validPassengers.stream().allMatch(this::isFreeCaptureSteed);

        if (!wasHandInteraction) {
            if (freeCapture) {
                ItemStack returnedEmpty = em.createPerchEgg(originalUses);
                giveOrDrop(player, returnedEmpty);
            } else if (originalUses > 1) {
                ItemStack returnedEmpty = em.createPerchEgg(originalUses - 1);
                giveOrDrop(player, returnedEmpty);
            }
        }
    }

    private static volatile boolean snapshotSpawnInit = false;
    private static Method craftEntityGetHandleMethod;
    private static Method nmsEntitySnapToMethod;
    private static Method craftWorldAddEntityWithPassengersMethod;

    /**
     * Spawns an EntitySnapshot using {@link CreatureSpawnEvent.SpawnReason#SPAWNER_EGG} instead of
     * Bukkit's default {@code SpawnReason.CUSTOM}, so GPFlags' "NoMonsterSpawn/NoMobSpawn Flag Ignores
     * Spawners and Eggs" setting (and other spawn-reason-aware plugins) treat Mob Eggs like spawn eggs.
     */
    private static Entity spawnSnapshotAsEgg(EntitySnapshot snapshot, Location loc) {
        World world = loc.getWorld();
        if (world == null) return null;

        if (!snapshotSpawnInit) {
            snapshotSpawnInit = true;
            try {
                Class<?> craftEntityClass = Class.forName("org.bukkit.craftbukkit.entity.CraftEntity");
                craftEntityGetHandleMethod = craftEntityClass.getMethod("getHandle");
                Class<?> nmsEntityClass = craftEntityGetHandleMethod.getReturnType();
                try {
                    nmsEntitySnapToMethod = nmsEntityClass.getMethod("absSnapTo", double.class, double.class, double.class, float.class, float.class);
                } catch (NoSuchMethodException e) {
                    nmsEntitySnapToMethod = nmsEntityClass.getMethod("setPos", double.class, double.class, double.class);
                }
                Class<?> craftWorldClass = Class.forName("org.bukkit.craftbukkit.CraftWorld");
                craftWorldAddEntityWithPassengersMethod = craftWorldClass.getMethod(
                        "addEntityWithPassengers", nmsEntityClass, CreatureSpawnEvent.SpawnReason.class);
            } catch (Throwable ignored) {
                craftEntityGetHandleMethod = null;
                nmsEntitySnapToMethod = null;
                craftWorldAddEntityWithPassengersMethod = null;
            }
        }

        if (craftEntityGetHandleMethod != null && nmsEntitySnapToMethod != null && craftWorldAddEntityWithPassengersMethod != null) {
            try {
                Entity unspawned = snapshot.createEntity(world);
                Object nmsEntity = craftEntityGetHandleMethod.invoke(unspawned);
                if (nmsEntitySnapToMethod.getParameterCount() == 5) {
                    nmsEntitySnapToMethod.invoke(nmsEntity, loc.getX(), loc.getY(), loc.getZ(), loc.getYaw(), loc.getPitch());
                } else {
                    nmsEntitySnapToMethod.invoke(nmsEntity, loc.getX(), loc.getY(), loc.getZ());
                }
                craftWorldAddEntityWithPassengersMethod.invoke(world, nmsEntity, CreatureSpawnEvent.SpawnReason.SPAWNER_EGG);
                return unspawned;
            } catch (Throwable ignored) {
                // Fall back to Bukkit API below
            }
        }
        return snapshot.createEntity(loc);
    }

    static boolean isPermissionDenied(Player player, Location loc, boolean checkMobSpawning) {
        if (loc == null || loc.getWorld() == null) return true;

        // 1. GriefPrevention claim trust check
        if (Bukkit.getPluginManager().getPlugin("GriefPrevention") != null) {
            try {
                if (GriefPrevention.instance != null) {
                    Claim claim = GriefPrevention.instance.dataStore.getClaimAt(loc, false, null);
                    if (claim != null) {
                        String denyReason = claim.allowBuild(player, Material.AIR);
                        if (denyReason == null) denyReason = claim.allowContainers(player);
                        if (denyReason != null) return true;
                    }
                }
            } catch (Exception ignored) {}
        }

        // 2. WorldGuard interact & mob-spawning flag checks (via reflection)
        if (Bukkit.getPluginManager().getPlugin("WorldGuard") != null) {
            try {
                Class<?> wgClass = Class.forName("com.sk89q.worldguard.WorldGuard");
                Object wg = wgClass.getMethod("getInstance").invoke(null);
                Object platform = wg.getClass().getMethod("getPlatform").invoke(wg);

                Class<?> wgPluginClass = Class.forName("com.sk89q.worldguard.bukkit.WorldGuardPlugin");
                Object wgPlugin = wgPluginClass.getMethod("inst").invoke(null);
                Object localPlayer = wgPluginClass.getMethod("wrapPlayer", Player.class).invoke(wgPlugin, player);

                Class<?> bukkitAdapter = Class.forName("com.sk89q.worldedit.bukkit.BukkitAdapter");
                Object weWorld = bukkitAdapter.getMethod("adapt", World.class).invoke(null, loc.getWorld());

                Object sessionManager = platform.getClass().getMethod("getSessionManager").invoke(platform);
                Class<?> localPlayerClass = Class.forName("com.sk89q.worldguard.LocalPlayer");
                Class<?> weWorldClass = Class.forName("com.sk89q.worldedit.world.World");
                boolean hasBypass = Boolean.TRUE.equals(
                        sessionManager.getClass().getMethod("hasBypass", localPlayerClass, weWorldClass)
                                .invoke(sessionManager, localPlayer, weWorld)
                );

                if (!hasBypass) {
                    Object regionContainer = platform.getClass().getMethod("getRegionContainer").invoke(platform);
                    Object query = regionContainer.getClass().getMethod("createQuery").invoke(regionContainer);
                    Object weLoc = bukkitAdapter.getMethod("adapt", Location.class).invoke(null, loc);

                    Class<?> weLocClass = Class.forName("com.sk89q.worldedit.util.Location");
                    Class<?> regionAssociableClass = Class.forName("com.sk89q.worldguard.protection.association.RegionAssociable");
                    Class<?> stateFlagClass = Class.forName("com.sk89q.worldguard.protection.flags.StateFlag");
                    Class<?> flagsClass = Class.forName("com.sk89q.worldguard.protection.flags.Flags");
                    Object interactFlag = flagsClass.getField("INTERACT").get(null);
                    Object mobSpawningFlag = flagsClass.getField("MOB_SPAWNING").get(null);

                    Object stateFlagArrayClass = Array.newInstance(stateFlagClass, 1);
                    Method testBuild = query.getClass().getMethod("testBuild", weLocClass, regionAssociableClass, stateFlagArrayClass.getClass());
                    Method testState = query.getClass().getMethod("testState", weLocClass, regionAssociableClass, stateFlagArrayClass.getClass());

                    Object interactArr = Array.newInstance(stateFlagClass, 1);
                    Array.set(interactArr, 0, interactFlag);
                    if (!Boolean.TRUE.equals(testBuild.invoke(query, weLoc, localPlayer, interactArr))) {
                        return true;
                    }

                    if (checkMobSpawning) {
                        Object mobArr = Array.newInstance(stateFlagClass, 1);
                        Array.set(mobArr, 0, mobSpawningFlag);
                        if (!Boolean.TRUE.equals(testState.invoke(query, weLoc, localPlayer, mobArr))) {
                            return true;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        return false;
    }

    private void freezeEntity(LivingEntity entity, int ticks) {
        entity.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, ticks, 255, false, false));
        entity.addPotionEffect(new PotionEffect(PotionEffectType.JUMP_BOOST, ticks, 250, false, false));
    }

    private void unfreezeEntity(LivingEntity entity) {
        entity.removePotionEffect(PotionEffectType.SLOWNESS);
        entity.removePotionEffect(PotionEffectType.JUMP_BOOST);
    }

    private void playSpawnAnimation(Location loc, LivingEntity entity) {
        new BukkitRunnable() {
            int ticks = 0;
            final int maxTicks = 10;
            @Override
            public void run() {
                if (ticks >= maxTicks) {
                    loc.getWorld().spawnParticle(Particle.CLOUD, loc, 10, 0.3, 0.1, 0.3, 0.05);
                    loc.getWorld().playSound(loc, Sound.ENTITY_CHICKEN_EGG, 0.1f, 0.5f);
                    if (entity != null && entity.isValid()) {
                        unfreezeEntity(entity);
                        for (Entity passenger : entity.getPassengers()) {
                            if (passenger instanceof LivingEntity livingPassenger) {
                                unfreezeEntity(livingPassenger);
                            }
                        }
                        entity.setVelocity(new Vector(0, -0.05, 0));
                    }
                    this.cancel();
                    return;
                }
                if (entity != null && entity.isValid()) {
                    Vector vel = entity.getVelocity();
                    entity.setVelocity(new Vector(0, vel.getY(), 0));
                }
                double height = 2.0 - (ticks * 0.2);
                double angle = ticks * 0.5;
                double x = Math.cos(angle) * 0.7;
                double z = Math.sin(angle) * 0.7;
                Location particleLoc = loc.clone().add(x, height, z);
                loc.getWorld().spawnParticle(Particle.END_ROD, particleLoc, 1, 0, 0, 0, 0);
                if (ticks % 2 == 0) {
                    float pitch = 2.0f - (ticks * 0.15f);
                    loc.getWorld().playSound(loc, Sound.ENTITY_CHICKEN_EGG, 0.1f, pitch);
                }
                ticks++;
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    private void giveOrDrop(Player player, ItemStack item) {
        var overflow = player.getInventory().addItem(item);
        for (ItemStack extra : overflow.values()) {
            player.getWorld().dropItem(player.getLocation(), extra);
        }
    }
}