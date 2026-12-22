package net.enthusia.loreitems.paper;

import com.destroystokyo.paper.event.player.PlayerArmorChangeEvent;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import net.enthusia.loreitems.application.ItemIdentityReadResult;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/**
 * Keeps the Crown on its holder's head until it is won, or its holder is killed. Every handover looks for it there, so a
 * Crown carried in the inventory could never be taken from its holder.
 */
final class PaperCrownLock implements Listener {
    private static final NamespacedKey ESCROW = new NamespacedKey("enthusialoreitems", "crown_exchange");
    private static final NamespacedKey INSTANCE = new NamespacedKey("enthusialoreitems", "instance");
    private static final NamespacedKey RECLAIMED = new NamespacedKey("enthusialoreitems", "crown_reclaimed");
    private static final NamespacedKey RELEASED = new NamespacedKey("enthusialoreitems", "crown_released");
    private static final Component REFUSAL = Component.text("It does not come off.", TextColor.color(0xD0C6A4));
    private final Plugin plugin;
    private final BooleanSupplier active;
    private final Predicate<ItemStack> wornOnHead;
    private final PaperItemIdentityCodec codec = new PaperItemIdentityCodec(PaperItemCodecThreadGuard.system());

    PaperCrownLock(Plugin plugin, BooleanSupplier active) {
        this(plugin, active, item -> item.getType().getEquipmentSlot() == EquipmentSlot.HEAD);
    }

    PaperCrownLock(Plugin plugin, BooleanSupplier active, Predicate<ItemStack> wornOnHead) {
        this.plugin = plugin;
        this.active = active;
        this.wornOnHead = wornOnHead;
    }

    /** Creative inventory changes arrive here too. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        HumanEntity clicker = event.getWhoClicked();
        if (!(clicker instanceof Player player) || !isOwnCrown(player, event.getCurrentItem())) return;
        event.setCancelled(true);
        player.sendActionBar(REFUSAL);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (isOwnCrown(event.getPlayer(), event.getItemDrop().getItemStack())) event.setCancelled(true);
    }

    /** Using another helmet from the hand would swap it with the worn one. A block that was clicked still works. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onUse(PlayerInteractEvent event) {
        var used = event.getItem();
        if (!event.getAction().isRightClick() || used == null || !wornOnHead.test(used)) return;
        if (!isOwnCrown(event.getPlayer(), event.getPlayer().getInventory().getHelmet())) return;
        event.setUseItemInHand(Event.Result.DENY);
        event.getPlayer().sendActionBar(REFUSAL);
    }

    /** Anything else that moves it, such as another plugin's command, is undone on the next tick. */
    @EventHandler
    public void onArmorChange(PlayerArmorChangeEvent event) {
        var player = event.getPlayer();
        if (event.getSlot() != EquipmentSlot.HEAD || !isOwnCrown(player, event.getOldItem())) return;
        plugin.getServer().getScheduler().runTask(plugin, () -> putBack(player));
    }

    /** Runs before recovery reads the joining holder. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        putBack(event.getPlayer());
    }

    /** Swaps the holder's own Crown with whatever they wear instead. Nothing is destroyed. */
    void putBack(Player player) {
        if (!holds(player) || !player.isOnline() || player.isDead()) return;
        var inventory = player.getInventory();
        if (isOwnCrown(player, inventory.getHelmet())) return;
        var worn = inventory.getHelmet();
        int slot = crownSlot(player);
        if (slot >= 0) {
            var crown = inventory.getItem(slot);
            inventory.setItem(slot, worn);
            wear(player, crown);
            return;
        }
        var cursor = player.getItemOnCursor();
        if (!isOwnCrown(player, cursor)) return;
        player.setItemOnCursor(worn);
        wear(player, cursor);
    }

    /** The inventory slot the holder's own Crown is in, or -1. */
    private int crownSlot(Player player) {
        var contents = player.getInventory().getContents();
        for (int slot = 0; slot < contents.length; slot++) {
            if (isOwnCrown(player, contents[slot])) return slot;
        }
        return -1;
    }

    /** Handovers compare against the saved player, so the save must show the Crown where it is. */
    private static void wear(Player player, ItemStack crown) {
        player.getInventory().setHelmet(crown);
        player.saveData();
    }

    /** False once a handover has begun: the Crown is then on its way off. */
    private boolean holds(Player player) {
        var data = player.getPersistentDataContainer();
        return active.getAsBoolean() && data.has(ESCROW) && !data.has(RECLAIMED) && !data.has(RELEASED);
    }

    private boolean isOwnCrown(Player player, ItemStack item) {
        if (item == null || item.getType() != Material.NETHERITE_HELMET || !holds(player)) return false;
        var escrow = player.getPersistentDataContainer().get(ESCROW, PersistentDataType.TAG_CONTAINER);
        return escrow != null && codec.readIdentity(item) instanceof ItemIdentityReadResult.Tracked tracked
                && tracked.identity().instanceId().value().toString().equals(escrow.get(INSTANCE, PersistentDataType.STRING));
    }
}
