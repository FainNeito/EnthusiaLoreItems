package net.enthusia.loreitems.paper;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.enthusia.loreitems.application.LoreItemIdentity;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemFrame;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/**
 * Remembers, for the rest of the tick, which tracked items are about to fall out of something that is
 * being broken or killed. Their drop is the same item moving, not a second copy of it.
 *
 * <p>Main-thread confined, like the events it listens to.
 */
final class PaperReleasedItems implements Listener {
    private final PaperPhysicalInventoryScanner scanner;
    private final PaperDeferredMainThreadActions deferredActions;
    private final Set<UUID> released = new HashSet<>();
    /** Whether a block type stores items, learned once per type so that explosions stay cheap. */
    private final Map<Material, Boolean> storesItems = new EnumMap<>(Material.class);

    PaperReleasedItems(
            PaperPhysicalInventoryScanner scanner, PaperDeferredMainThreadActions deferredActions) {
        this.scanner = Objects.requireNonNull(scanner, "scanner");
        this.deferredActions = Objects.requireNonNull(deferredActions, "deferredActions");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        expectFromBlocks(event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        expectFromBlocks(event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHangingBreak(HangingBreakEvent event) {
        if (event.getEntity() instanceof ItemFrame frame) {
            expect(frame.getItem());
        }
    }

    /** A hit can knock the item out of a frame, or break an armor stand. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDisplayDamage(EntityDamageEvent event) {
        expectFromDisplay(event.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onArmorStandDeath(EntityDeathEvent event) {
        if (event.getEntity() instanceof ArmorStand) {
            event.getDrops().forEach(this::expect);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVehicleDestroy(VehicleDestroyEvent event) {
        if (event.getVehicle() instanceof InventoryHolder holder) {
            expectAll(holder.getInventory());
        }
    }

    void expect(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return;
        }
        boolean first = released.isEmpty();
        for (LoreItemIdentity identity : scanner.trackedIdentities(item)) {
            released.add(identity.instanceId().value());
        }
        if (first && !released.isEmpty()) {
            deferredActions.schedule(released::clear);
        }
    }

    /** True once for an item that was expected to drop. */
    boolean arrived(LoreItemIdentity identity) {
        return released.remove(identity.instanceId().value());
    }

    void clear() {
        released.clear();
    }

    private void expectFromDisplay(Entity entity) {
        if (entity instanceof ItemFrame frame) {
            expect(frame.getItem());
        } else if (entity instanceof ArmorStand stand) {
            Arrays.stream(stand.getEquipment().getArmorContents()).forEach(this::expect);
            expect(stand.getEquipment().getItemInMainHand());
            expect(stand.getEquipment().getItemInOffHand());
        }
    }

    private void expectFromBlocks(List<Block> blocks) {
        for (Block block : blocks) {
            if (Boolean.FALSE.equals(storesItems.get(block.getType()))) {
                continue;
            }
            BlockState state = block.getState(false);
            storesItems.put(block.getType(), state instanceof InventoryHolder);
            if (state instanceof InventoryHolder holder) {
                expectAll(holder.getInventory());
            }
        }
    }

    private void expectAll(Inventory inventory) {
        for (ItemStack item : inventory.getContents()) {
            expect(item);
        }
    }
}
