package me.perch.listeners;

import com.destroystokyo.paper.MaterialTags;
import me.perch.Eggs;
import me.perch.manager.EggManager;
import me.ryanhamshire.GriefPrevention.Claim;
import me.ryanhamshire.GriefPrevention.GriefPrevention;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Automatically converts legacy empty SafariNets into PerchEggs Mob Eggs,
 * seamlessly releases mobs stored inside legacy filled SafariNets (returning a converted
 * Mob Egg if the SafariNet was reusable), and blocks anvil renaming / dispenser use.
 * Allows SafariNet and PerchPatches to be removed cleanly with zero lost mobs or items.
 */
public class SafariNetConverter implements Listener {

    private final Eggs plugin;
    private final Set<UUID> notifiedPlayers = ConcurrentHashMap.newKeySet();

    // Cached NMS reflection handles (lazy-initialized once)
    private volatile boolean nmsInitialized = false;
    private volatile boolean nmsAvailable = false;

    private Method craftItemAsNmsCopy;
    private Method nmsItemGetComponents;
    private Method componentMapGet;
    private Object dataComponentCustomData;
    private Method customDataCopyTag;
    private Method compoundGetString;
    private Method compoundRemove;
    private Method compoundPutInt;
    private Method compoundContains;
    private Method compoundGetList;
    private Method compoundPut;
    private Method compoundKeySet;
    private Method compoundGet;
    private Method compoundMerge;
    private Class<?> compoundTagClass;
    private Class<?> listTagClass;
    private Method doubleTagValueOf;
    private Method tagParserParseCompound;
    private Object discardingProblemReporter;
    private Method craftWorldGetHandle;
    private Method levelRegistryAccess;
    private Method tagValueInputCreate;
    private Method entityTypeLoadRecursive;
    private Object spawnReasonSpawnItemUse;
    private Object entityProcessorNop;
    private Class<?> nmsLivingEntityClass;
    private Method livingReadAdditionalSaveData;
    private Method nmsEntityGetBukkitEntity;
    private Method craftEntityReadBukkitValues;
    private Method nmsEntityAbsSnapTo;
    private Method levelAddWithUUID;
    private Method levelTryAddFreshEntityWithPassengers;
    private Method nmsEntityGetSelfAndPassengers;

    public SafariNetConverter(Eggs plugin) {
        this.plugin = plugin;
    }

    private enum EmptySafariType {
        SINGLE_USE,
        REUSABLE
    }

    // -------------------------------------------------------------------------
    // Detection helpers
    // -------------------------------------------------------------------------

    private String getPlainDisplayName(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return null;
        Component comp = meta.displayName();
        if (comp == null) return null;
        return PlainTextComponentSerializer.plainText().serialize(comp);
    }

    private boolean isLegacySafariNetName(String plainName) {
        if (plainName == null) return false;
        String lower = plainName.toLowerCase(Locale.ROOT);
        return lower.contains("safarinet") || lower.contains("safari net");
    }

    private boolean hasAuthenticSafariNetTag(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return false;
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            for (var key : meta.getPersistentDataContainer().getKeys()) {
                if (key.getNamespace().toLowerCase(Locale.ROOT).contains("safarinet")
                        || key.getKey().toLowerCase(Locale.ROOT).contains("safarinet")) {
                    return true;
                }
            }
        }
        initNmsIfNeeded();
        if (!nmsAvailable) return false;
        try {
            Object nmsItem = craftItemAsNmsCopy.invoke(null, item);
            if (nmsItem == null) return false;
            Object components = nmsItemGetComponents.invoke(nmsItem);
            if (components == null) return false;
            Object customData = componentMapGet.invoke(components, dataComponentCustomData);
            if (customData == null) return false;
            Object tag = customDataCopyTag.invoke(customData);
            if (tag == null) return false;
            @SuppressWarnings("unchecked")
            Set<String> keys = (Set<String>) compoundKeySet.invoke(tag);
            for (String k : keys) {
                if (k != null && k.toLowerCase(Locale.ROOT).contains("safarinet")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private EmptySafariType detectEmptySafariNet(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) return null;
        if (plugin.getEggManager().isPerchEgg(item)) return null;
        if (!MaterialTags.SPAWN_EGGS.isTagged(item.getType())) return null;

        // If it carries filled SafariNetData NBT, it is NOT empty
        if (readSafariNetDataBase64(item) != null) return null;

        // Require an authentic SafariNet PDC/CustomData tag so renamed vanilla spawn eggs CANNOT forge 20-use Mob Eggs!
        if (!hasAuthenticSafariNetTag(item)) return null;

        String plainName = getPlainDisplayName(item);
        if (!isLegacySafariNetName(plainName)) return null;

        String lower = plainName.toLowerCase(Locale.ROOT);
        if (lower.contains("re-usable") || lower.contains("reusable")) {
            return EmptySafariType.REUSABLE;
        }
        if (lower.contains("single-use") || lower.contains("singleuse")) {
            return EmptySafariType.SINGLE_USE;
        }
        return !item.getEnchantments().isEmpty() ? EmptySafariType.REUSABLE : EmptySafariType.SINGLE_USE;
    }

    private boolean isFilledSafariNet(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) return false;
        if (plugin.getEggManager().isPerchEgg(item)) return false;
        return readSafariNetDataBase64(item) != null;
    }

    private ItemStack createConvertedEgg(EmptySafariType type, int amount) {
        int uses = (type == EmptySafariType.REUSABLE)
                ? plugin.getConfigManager().getSafariNetReusableUses()
                : plugin.getConfigManager().getSafariNetSingleUseUses();
        ItemStack converted = plugin.getEggManager().createPerchEgg(Math.max(1, uses));
        converted.setAmount(Math.max(1, amount));
        return converted;
    }

    private void notifyConverted(Player player) {
        if (player == null) return;
        UUID id = player.getUniqueId();
        if (notifiedPlayers.add(id)) {
            player.sendMessage(plugin.getConfigManager().parse(
                    "&8» &fYour legacy SafariNet has been automatically converted into a &#48ab76Mob Egg&f!"));
            Bukkit.getScheduler().runTaskLater(plugin, () -> notifiedPlayers.remove(id), 40L);
        }
    }

    private boolean convertEmptyInInventory(Player player) {
        PlayerInventory inv = player.getInventory();
        boolean changed = false;
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack item = inv.getItem(i);
            EmptySafariType type = detectEmptySafariNet(item);
            if (type != null) {
                inv.setItem(i, createConvertedEgg(type, item.getAmount()));
                changed = true;
            }
        }
        if (changed) {
            player.updateInventory();
            notifyConverted(player);
        }
        return changed;
    }

    // -------------------------------------------------------------------------
    // Event listeners
    // -------------------------------------------------------------------------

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

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (player.isOnline()) {
                convertEmptyInInventory(player);
            }
        }, 20L);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onItemHeld(PlayerItemHeldEvent event) {
        Player player = event.getPlayer();
        ItemStack item = player.getInventory().getItem(event.getNewSlot());
        EmptySafariType type = detectEmptySafariNet(item);
        if (type != null) {
            player.getInventory().setItem(event.getNewSlot(), createConvertedEgg(type, item.getAmount()));
            notifyConverted(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        ItemStack stack = event.getItem().getItemStack();
        EmptySafariType type = detectEmptySafariNet(stack);
        if (type != null) {
            event.getItem().setItemStack(createConvertedEgg(type, stack.getAmount()));
            notifyConverted(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        ItemStack current = event.getCurrentItem();
        if (current == null || current.getType().isAir()) return;

        // Replicate PerchPatches SafariNetsRenaming: block renaming any SafariNet in an anvil
        if (event.getInventory().getType() == InventoryType.ANVIL
                && MaterialTags.SPAWN_EGGS.isTagged(current.getType())) {
            String plainName = getPlainDisplayName(current);
            if (isLegacySafariNetName(plainName) || isFilledSafariNet(current)) {
                event.setCancelled(true);
                return;
            }
        }

        EmptySafariType type = detectEmptySafariNet(current);
        if (type != null) {
            event.setCurrentItem(createConvertedEgg(type, current.getAmount()));
            notifyConverted(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockDispense(BlockDispenseEvent event) {
        ItemStack item = event.getItem();
        if (detectEmptySafariNet(item) != null || isFilledSafariNet(item)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        EquipmentSlot handSlot = event.getHand();
        if (handSlot != EquipmentSlot.HAND && handSlot != EquipmentSlot.OFF_HAND) return;
        Player player = event.getPlayer();
        ItemStack hand = getHandItem(player, handSlot);

        EmptySafariType emptyType = detectEmptySafariNet(hand);
        if (emptyType != null) {
            event.setCancelled(true);
            setHandItem(player, handSlot, createConvertedEgg(emptyType, hand.getAmount()));
            notifyConverted(player);
            return;
        }
        if (isFilledSafariNet(hand)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent event) {
        EquipmentSlot handSlot = event.getHand();
        if (handSlot != EquipmentSlot.HAND && handSlot != EquipmentSlot.OFF_HAND) return;
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;

        Player player = event.getPlayer();
        ItemStack item = event.getItem();
        if (item == null || item.getType().isAir()) return;

        // 1. Empty SafariNet -> auto-convert immediately instead of spawning a vanilla Ghast!
        EmptySafariType emptyType = detectEmptySafariNet(item);
        if (emptyType != null) {
            event.setCancelled(true);
            event.setUseItemInHand(Event.Result.DENY);
            setHandItem(player, handSlot, createConvertedEgg(emptyType, item.getAmount()));
            notifyConverted(player);
            return;
        }

        // 2. Filled SafariNet -> release stored mob with 100% intact NBT, return converted egg if reusable
        String base64 = readSafariNetDataBase64(item);
        if (base64 == null) return;

        if (event.getAction() == Action.RIGHT_CLICK_BLOCK && event.getClickedBlock() != null) {
            Block clicked = event.getClickedBlock();
            Material clickedType = clicked.getType();
            boolean shouldUseBlock = clickedType.isInteractable()
                    && !Tag.FENCES.isTagged(clickedType)
                    && clickedType != Material.SWEET_BERRY_BUSH;
            if (!player.isSneaking() && shouldUseBlock) {
                return;
            }

            event.setCancelled(true);
            event.setUseItemInHand(Event.Result.DENY);

            BlockFace face = event.getBlockFace();
            Location spawnLoc = clicked.getRelative(face).getLocation().add(0.5, 0.0, 0.5);
            spawnLoc.setYaw(player.getLocation().getYaw() + 180.0f);

            if (EggListener.isPermissionDenied(player, clicked.getLocation(), false)
                    || EggListener.isPermissionDenied(player, spawnLoc, true)) {
                player.sendMessage(plugin.getConfigManager().getMessage("messages.no-permission"));
                return;
            }

            ReleaseOutcome outcome = spawnFromSafariNetBase64(base64, item, spawnLoc);
            if (!outcome.success) {
                player.sendMessage(plugin.getConfigManager().parse(
                        "&8» &cCould not release this legacy SafariNet here."));
                return;
            }

            if (player.getGameMode() != GameMode.CREATIVE) {
                if (item.getAmount() > 1) {
                    item.setAmount(item.getAmount() - 1);
                } else {
                    setHandItem(player, handSlot, null);
                }
            }

            spawnLoc.getWorld().spawnParticle(Particle.CLOUD, spawnLoc, 10, 0.3, 0.2, 0.3, 0.05);
            spawnLoc.getWorld().playSound(spawnLoc, Sound.ENTITY_CHICKEN_EGG, 0.3f, 0.8f);

            if (outcome.reusable) {
                ItemStack converted = createConvertedEgg(EmptySafariType.REUSABLE, 1);
                var overflow = player.getInventory().addItem(converted);
                for (ItemStack extra : overflow.values()) {
                    player.getWorld().dropItem(player.getLocation(), extra);
                }
                player.sendMessage(plugin.getConfigManager().parse(
                        "&8» &fReleased your mob and converted the reusable SafariNet into a &#48ab76Mob Egg&f!"));
            }
        } else {
            event.setCancelled(true);
            event.setUseItemInHand(Event.Result.DENY);
        }
    }

    // -------------------------------------------------------------------------
    // Reflection bridge matching Paper/Universe 26.2/26.3 NMS (exact SafariNet v26_2 layout)
    // -------------------------------------------------------------------------

    private void initNmsIfNeeded() {
        if (nmsInitialized) return;
        synchronized (this) {
            if (nmsInitialized) return;
            try {
                Class<?> craftItemStack = Class.forName("org.bukkit.craftbukkit.inventory.CraftItemStack");
                craftItemAsNmsCopy = craftItemStack.getMethod("asNMSCopy", ItemStack.class);

                Class<?> nmsItemStack = Class.forName("net.minecraft.world.item.ItemStack");
                nmsItemGetComponents = nmsItemStack.getMethod("getComponents");

                Class<?> dataComponentMap = Class.forName("net.minecraft.core.component.DataComponentMap");
                Class<?> dataComponentType = Class.forName("net.minecraft.core.component.DataComponentType");
                componentMapGet = dataComponentMap.getMethod("get", dataComponentType);

                Class<?> dataComponents = Class.forName("net.minecraft.core.component.DataComponents");
                dataComponentCustomData = dataComponents.getField("CUSTOM_DATA").get(null);

                Class<?> customDataClass = Class.forName("net.minecraft.world.item.component.CustomData");
                customDataCopyTag = customDataClass.getMethod("copyTag");

                compoundTagClass = Class.forName("net.minecraft.nbt.CompoundTag");
                listTagClass = Class.forName("net.minecraft.nbt.ListTag");
                Class<?> tagClass = Class.forName("net.minecraft.nbt.Tag");
                Class<?> doubleTagClass = Class.forName("net.minecraft.nbt.DoubleTag");

                compoundGetString = compoundTagClass.getMethod("getString", String.class);
                compoundRemove = compoundTagClass.getMethod("remove", String.class);
                compoundPutInt = compoundTagClass.getMethod("putInt", String.class, int.class);
                compoundContains = compoundTagClass.getMethod("contains", String.class);
                compoundGetList = compoundTagClass.getMethod("getList", String.class);
                compoundPut = compoundTagClass.getMethod("put", String.class, tagClass);
                compoundKeySet = compoundTagClass.getMethod("keySet");
                compoundGet = compoundTagClass.getMethod("get", String.class);
                compoundMerge = compoundTagClass.getMethod("merge", compoundTagClass);
                doubleTagValueOf = doubleTagClass.getMethod("valueOf", double.class);

                Class<?> tagParserClass = Class.forName("net.minecraft.nbt.TagParser");
                tagParserParseCompound = tagParserClass.getMethod("parseCompoundFully", String.class);

                Class<?> problemReporterClass = Class.forName("net.minecraft.util.ProblemReporter");
                discardingProblemReporter = problemReporterClass.getField("DISCARDING").get(null);

                Class<?> craftWorldClass = Class.forName("org.bukkit.craftbukkit.CraftWorld");
                craftWorldGetHandle = craftWorldClass.getMethod("getHandle");

                Class<?> levelClass = Class.forName("net.minecraft.world.level.Level");
                Class<?> serverLevelClass = Class.forName("net.minecraft.server.level.ServerLevel");
                levelRegistryAccess = levelClass.getMethod("registryAccess");

                Class<?> holderProviderClass = Class.forName("net.minecraft.core.HolderLookup$Provider");
                Class<?> tagValueInputClass = Class.forName("net.minecraft.world.level.storage.TagValueInput");
                Class<?> valueInputClass = Class.forName("net.minecraft.world.level.storage.ValueInput");
                tagValueInputCreate = tagValueInputClass.getMethod("create", problemReporterClass, holderProviderClass, compoundTagClass);

                Class<?> entityTypeClass = Class.forName("net.minecraft.world.entity.EntityType");
                Class<?> spawnReasonClass = Class.forName("net.minecraft.world.entity.EntitySpawnReason");
                Class<?> entityProcessorClass = Class.forName("net.minecraft.world.entity.EntityProcessor");
                entityTypeLoadRecursive = entityTypeClass.getMethod("loadEntityRecursive",
                        valueInputClass, levelClass, spawnReasonClass, entityProcessorClass);
                spawnReasonSpawnItemUse = Enum.valueOf((Class<Enum>) spawnReasonClass, "SPAWN_ITEM_USE");
                entityProcessorNop = entityProcessorClass.getField("NOP").get(null);

                Class<?> nmsEntityClass = Class.forName("net.minecraft.world.entity.Entity");
                nmsLivingEntityClass = Class.forName("net.minecraft.world.entity.LivingEntity");
                livingReadAdditionalSaveData = nmsLivingEntityClass.getDeclaredMethod("readAdditionalSaveData", valueInputClass);
                livingReadAdditionalSaveData.setAccessible(true);

                nmsEntityGetBukkitEntity = nmsEntityClass.getMethod("getBukkitEntity");
                Class<?> craftEntityClass = Class.forName("org.bukkit.craftbukkit.entity.CraftEntity");
                craftEntityReadBukkitValues = craftEntityClass.getMethod("readBukkitValues", valueInputClass);
                nmsEntityAbsSnapTo = nmsEntityClass.getMethod("absSnapTo", double.class, double.class, double.class, float.class, float.class);

                levelAddWithUUID = serverLevelClass.getMethod("addWithUUID", nmsEntityClass, CreatureSpawnEvent.SpawnReason.class);
                try {
                    levelTryAddFreshEntityWithPassengers = serverLevelClass.getMethod(
                            "tryAddFreshEntityWithPassengers", nmsEntityClass, CreatureSpawnEvent.SpawnReason.class);
                } catch (NoSuchMethodException ignored) {
                    levelTryAddFreshEntityWithPassengers = null;
                }
                try {
                    nmsEntityGetSelfAndPassengers = nmsEntityClass.getMethod("getSelfAndPassengers");
                } catch (NoSuchMethodException ignored) {
                    nmsEntityGetSelfAndPassengers = null;
                }

                nmsAvailable = true;
            } catch (Throwable t) {
                plugin.getLogger().warning("[SafariNetConverter] NMS reflection init failed: " + t.getClass().getSimpleName() + ": " + t.getMessage());
                nmsAvailable = false;
            } finally {
                nmsInitialized = true;
            }
        }
    }

    private String readSafariNetDataBase64(ItemStack item) {
        initNmsIfNeeded();
        if (!nmsAvailable || item == null) return null;
        try {
            Object nmsItem = craftItemAsNmsCopy.invoke(null, item);
            if (nmsItem == null) return null;
            Object components = nmsItemGetComponents.invoke(nmsItem);
            if (components == null) return null;
            Object customData = componentMapGet.invoke(components, dataComponentCustomData);
            if (customData == null) return null;
            Object tag = customDataCopyTag.invoke(customData);
            if (tag == null) return null;
            Object strObj = compoundGetString.invoke(tag, "SafariNetData");
            if (strObj instanceof Optional<?> opt) {
                return opt.map(Object::toString).filter(s -> !s.isEmpty()).orElse(null);
            }
            if (strObj instanceof String s && !s.isEmpty()) {
                return s;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private record ReleaseOutcome(boolean success, boolean reusable) {}

    @SuppressWarnings("unchecked")
    private ReleaseOutcome spawnFromSafariNetBase64(String base64, ItemStack item, Location loc) {
        initNmsIfNeeded();
        if (!nmsAvailable) return new ReleaseOutcome(false, false);
        try {
            String snbt = new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
            Object entityCompound = tagParserParseCompound.invoke(null, snbt);
            if (entityCompound == null) return new ReleaseOutcome(false, false);

            // Detect reusable vs single-use
            boolean reusable = false;
            Object typeObj = compoundGetString.invoke(entityCompound, "safariNetType");
            String typeStr = null;
            if (typeObj instanceof Optional<?> opt && opt.isPresent()) {
                typeStr = opt.get().toString();
            } else if (typeObj instanceof String s && !s.isEmpty()) {
                typeStr = s;
            }
            if (typeStr != null) {
                reusable = typeStr.equalsIgnoreCase("REUSABLE");
            } else {
                String plain = getPlainDisplayName(item);
                if (plain != null) {
                    String lower = plain.toLowerCase(Locale.ROOT);
                    reusable = lower.contains("re-usable") || lower.contains("reusable");
                }
            }

            fixStoredEnchantments(entityCompound);

            compoundRemove.invoke(entityCompound, "UUID");
            compoundRemove.invoke(entityCompound, "listener");
            compoundRemove.invoke(entityCompound, "SleepingX");
            compoundRemove.invoke(entityCompound, "SleepingY");
            compoundRemove.invoke(entityCompound, "SleepingZ");
            compoundPutInt.invoke(entityCompound, "HomePosX", loc.getBlockX());
            compoundPutInt.invoke(entityCompound, "HomePosY", loc.getBlockY());
            compoundPutInt.invoke(entityCompound, "HomePosZ", loc.getBlockZ());

            if (Boolean.TRUE.equals(compoundContains.invoke(entityCompound, "Pos"))) {
                Object posOpt = compoundGetList.invoke(entityCompound, "Pos");
                Object listTag = (posOpt instanceof Optional<?> opt) ? opt.orElse(null) : posOpt;
                if (listTag instanceof java.util.List<?> list && list.size() >= 3) {
                    java.util.List<Object> mut = (java.util.List<Object>) list;
                    mut.set(0, doubleTagValueOf.invoke(null, loc.getX()));
                    mut.set(1, doubleTagValueOf.invoke(null, loc.getY()));
                    mut.set(2, doubleTagValueOf.invoke(null, loc.getZ()));
                    compoundPut.invoke(entityCompound, "Pos", listTag);
                }
            }
            compoundPutInt.invoke(entityCompound, "APX", loc.getBlockX());
            compoundPutInt.invoke(entityCompound, "APY", loc.getBlockY());
            compoundPutInt.invoke(entityCompound, "APZ", loc.getBlockZ());

            World world = loc.getWorld();
            if (world == null) return new ReleaseOutcome(false, reusable);
            Object serverLevel = craftWorldGetHandle.invoke(world);
            Object registryAccess = levelRegistryAccess.invoke(serverLevel);

            Object valueInput1 = tagValueInputCreate.invoke(null, discardingProblemReporter, registryAccess, entityCompound);
            Object nmsEntity = entityTypeLoadRecursive.invoke(null, valueInput1, serverLevel, spawnReasonSpawnItemUse, entityProcessorNop);
            if (nmsEntity == null) return new ReleaseOutcome(false, reusable);

            Object valueInput2 = tagValueInputCreate.invoke(null, discardingProblemReporter, registryAccess, entityCompound);
            if (nmsLivingEntityClass.isInstance(nmsEntity)) {
                livingReadAdditionalSaveData.invoke(nmsEntity, valueInput2);
            }
            Object bukkitEntity = nmsEntityGetBukkitEntity.invoke(nmsEntity);
            if (bukkitEntity != null) {
                craftEntityReadBukkitValues.invoke(bukkitEntity, valueInput2);
            }

            nmsEntityAbsSnapTo.invoke(nmsEntity, loc.getX(), loc.getY(), loc.getZ(), loc.getYaw(), loc.getPitch());
            Object added;
            if (levelTryAddFreshEntityWithPassengers != null) {
                added = levelTryAddFreshEntityWithPassengers.invoke(serverLevel, nmsEntity, CreatureSpawnEvent.SpawnReason.SPAWNER_EGG);
            } else {
                added = levelAddWithUUID.invoke(serverLevel, nmsEntity, CreatureSpawnEvent.SpawnReason.SPAWNER_EGG);
                if (Boolean.TRUE.equals(added) && nmsEntityGetSelfAndPassengers != null) {
                    Object streamObj = nmsEntityGetSelfAndPassengers.invoke(nmsEntity);
                    if (streamObj instanceof java.util.stream.Stream<?> stream) {
                        stream.skip(1).forEach(passenger -> {
                            try {
                                nmsEntityAbsSnapTo.invoke(passenger, loc.getX(), loc.getY(), loc.getZ(), loc.getYaw(), loc.getPitch());
                                levelAddWithUUID.invoke(serverLevel, passenger, CreatureSpawnEvent.SpawnReason.SPAWNER_EGG);
                            } catch (Throwable ignored) {}
                        });
                    }
                }
            }

            if (bukkitEntity instanceof Entity entity && !entity.getWorld().getName().equals(world.getName())) {
                entity.teleport(loc);
            }

            return new ReleaseOutcome(Boolean.TRUE.equals(added), reusable);
        } catch (Throwable t) {
            plugin.getLogger().warning("[SafariNetConverter] Failed to release legacy SafariNet: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            t.printStackTrace();
            return new ReleaseOutcome(false, false);
        }
    }

    private void fixStoredEnchantments(Object tag) {
        try {
            if (listTagClass.isInstance(tag) && tag instanceof Iterable<?> iter) {
                for (Object child : iter) {
                    fixStoredEnchantments(child);
                }
            } else if (compoundTagClass.isInstance(tag)) {
                Set<String> keys = (Set<String>) compoundKeySet.invoke(tag);
                for (String key : keys.toArray(new String[0])) {
                    Object child = compoundGet.invoke(tag, key);
                    if ("minecraft:stored_enchantments".equals(key) && compoundTagClass.isInstance(child)) {
                        Object levels = compoundGet.invoke(child, "levels");
                        if (compoundTagClass.isInstance(levels)) {
                            compoundMerge.invoke(child, levels);
                            compoundRemove.invoke(child, "levels");
                        }
                    } else if (listTagClass.isInstance(child) || compoundTagClass.isInstance(child)) {
                        fixStoredEnchantments(child);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
