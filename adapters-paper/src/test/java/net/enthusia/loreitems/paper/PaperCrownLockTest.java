package net.enthusia.loreitems.paper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import net.enthusia.loreitems.application.LoreItemIdentity;
import net.enthusia.loreitems.domain.LoreDefinitionId;
import net.enthusia.loreitems.domain.LoreInstanceId;
import net.enthusia.loreitems.domain.TemplateRevision;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Item;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.inventory.SimpleInventoryViewMock;

class PaperCrownLockTest {
    private static final int HEAD_SLOT = 5;
    private final AtomicBoolean active = new AtomicBoolean(true);
    private PaperCrownLock lock;
    private SavedPlayer holder;
    private ItemStack crown;

    @BeforeEach void setUp() {
        ServerMock server = MockBukkit.mock();
        lock = new PaperCrownLock(MockBukkit.createMockPlugin(), active::get, item -> item.getType() == Material.IRON_HELMET);
        holder = new SavedPlayer(server);
        server.addPlayer(holder);
        var instance = UUID.randomUUID();
        crown = crown(instance);
        var data = holder.getPersistentDataContainer();
        var escrow = data.getAdapterContext().newPersistentDataContainer();
        escrow.set(key("instance"), PersistentDataType.STRING, instance.toString());
        data.set(key("crown_exchange"), PersistentDataType.TAG_CONTAINER, escrow);
        holder.getInventory().setHelmet(crown);
    }

    /** The mock server cannot save players; the lock only has to ask for it. */
    private static final class SavedPlayer extends PlayerMock {
        private int saves;

        SavedPlayer(ServerMock server) { super(server, "Holder", UUID.randomUUID()); }

        @Override public void saveData() { saves++; }
    }

    /** The mock view cannot translate slots; every click here is on the head slot. */
    private static final class HeadView extends SimpleInventoryViewMock {
        HeadView(PlayerMock player) {
            super(player, player.getInventory(), player.getInventory(), InventoryType.CRAFTING);
        }

        @Override public int convertSlot(int raw) { return raw; }

        @Override public ItemStack getItem(int raw) { return getPlayer().getInventory().getHelmet(); }

        @Override public void setItem(int raw, ItemStack item) { getPlayer().getInventory().setHelmet(item); }
    }

    @AfterEach void tearDown() { MockBukkit.unmock(); }

    private static NamespacedKey key(String name) { return new NamespacedKey("enthusialoreitems", name); }

    private static ItemStack crown(UUID instance) {
        return new PaperItemIdentityCodec(new PaperItemCodecThreadGuard(() -> true)).writeIdentity(
                ItemStack.of(Material.NETHERITE_HELMET), new LoreItemIdentity(new LoreDefinitionId(UUID.randomUUID()),
                        new LoreInstanceId(instance), new TemplateRevision(1)));
    }

    private boolean clickBlocked(ItemStack clicked, ClickType type) {
        holder.getInventory().setHelmet(clicked);
        var event = new InventoryClickEvent(new HeadView(holder), InventoryType.SlotType.ARMOR, HEAD_SLOT, type,
                InventoryAction.PICKUP_ALL);
        event.setCurrentItem(clicked);
        lock.onClick(event);
        return event.isCancelled();
    }

    private Event.Result useOf(Material held) {
        var event = new PlayerInteractEvent(holder, Action.RIGHT_CLICK_AIR, ItemStack.of(held), null,
                org.bukkit.block.BlockFace.SELF, EquipmentSlot.HAND);
        lock.onUse(event);
        return event.useItemInHand();
    }

    @ParameterizedTest
    @EnumSource(value = ClickType.class, names = {"LEFT", "RIGHT", "SHIFT_LEFT", "NUMBER_KEY", "SWAP_OFFHAND", "DROP", "CREATIVE"})
    void noClickTakesTheCrownOff(ClickType type) {
        assertTrue(clickBlocked(crown, type));
    }

    @Test void otherHelmetsStillComeOff() {
        assertFalse(clickBlocked(ItemStack.of(Material.NETHERITE_HELMET), ClickType.LEFT));
        assertFalse(clickBlocked(crown(UUID.randomUUID()), ClickType.LEFT));
    }

    @Test void nothingIsLockedWhileTheCrownIsOffOrBeingHandedOver() {
        active.set(false);
        assertFalse(clickBlocked(crown, ClickType.LEFT));
        active.set(true);
        holder.getPersistentDataContainer().set(key("crown_reclaimed"), PersistentDataType.STRING, "operation");
        assertFalse(clickBlocked(crown, ClickType.LEFT));
    }

    @Test void anotherHelmetCannotBeSwappedOnFromTheHand() {
        assertEquals(Event.Result.DENY, useOf(Material.IRON_HELMET));
        assertFalse(useOf(Material.BREAD) == Event.Result.DENY);
        holder.getInventory().setHelmet(null);
        assertFalse(useOf(Material.IRON_HELMET) == Event.Result.DENY);
    }

    @Test void theCrownCannotBeDropped() {
        Item dropped = holder.getWorld().dropItem(holder.getLocation(), crown);
        var event = new PlayerDropItemEvent(holder, dropped);
        lock.onDrop(event);
        assertTrue(event.isCancelled());
    }

    @Test void aCrownMovedAnotherWayGoesBackOnAndNothingIsLost() {
        var iron = ItemStack.of(Material.IRON_HELMET);
        holder.getInventory().setHelmet(iron);
        holder.getInventory().setItem(11, crown);
        lock.putBack(holder);
        assertEquals(crown, holder.getInventory().getHelmet());
        assertEquals(iron, holder.getInventory().getItem(11));
        assertEquals(1, holder.saves);
    }

    @Test void aCrownOnTheCursorGoesBackOn() {
        holder.getInventory().setHelmet(null);
        holder.setItemOnCursor(crown);
        lock.putBack(holder);
        assertEquals(crown, holder.getInventory().getHelmet());
        assertTrue(holder.getItemOnCursor().getType().isAir());
    }

    @Test void aCrownThatWasHandedOverIsNotPutBack() {
        holder.getPersistentDataContainer().set(key("crown_released"), PersistentDataType.STRING, "operation");
        holder.getInventory().setHelmet(null);
        holder.getInventory().setItem(11, crown);
        lock.putBack(holder);
        assertNull(holder.getInventory().getHelmet());
        assertEquals(0, holder.saves);
    }
}
