package net.enthusia.loreitems.paper;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import net.enthusia.loreitems.application.CrownEquipmentRecovery;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

class PaperCrownJoinRecoveryTest {
    private ServerMock server;
    private Plugin plugin;
    private final AtomicInteger attempts = new AtomicInteger();
    private final List<UUID> clearances = new ArrayList<>();
    private final CrownEquipmentRecovery recovery = new CrownEquipmentRecovery() {
        @Override public CompletionStage<Optional<Receipt>> findEquipped(UUID holder) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        @Override public CompletionStage<Optional<Delivery>> takeReleased(UUID killer) {
            attempts.incrementAndGet();
            return CompletableFuture.completedFuture(Optional.empty());
        }
        @Override public CompletionStage<Optional<ReleasedReclamation>> releasedReclamation(UUID holder, UUID operation) {
            clearances.add(operation);
            return CompletableFuture.completedFuture(Optional.empty());
        }
    };

    @BeforeEach void setUp() {
        server = MockBukkit.mock();
        plugin = MockBukkit.createMockPlugin();
    }

    @AfterEach void tearDown() { MockBukkit.unmock(); }

    /** Joined with a worn helmet and every other slot occupied; the join's own delivery attempt is not counted. */
    private PlayerMock fullWithHelmet() {
        PlayerMock player = server.addPlayer();
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getSize(); slot++) inventory.setItem(slot, new ItemStack(Material.STONE, 64));
        inventory.setHelmet(new ItemStack(Material.DIAMOND_HELMET));
        attempts.set(0);
        return player;
    }

    @Test void fullRecipientWearingAHelmetIsDeliveredAtOnce() {
        var joins = new PaperCrownJoinRecovery(plugin, recovery, () -> true);
        joins.register();
        PlayerMock player = fullWithHelmet();
        joins.deliver(player.getUniqueId());
        server.getScheduler().performOneTick();
        assertEquals(1, attempts.get());
    }

    @Test void recipientWhoWasDeadIsDeliveredOnRespawn() {
        var joins = new PaperCrownJoinRecovery(plugin, recovery, () -> true);
        joins.register();
        PlayerMock player = fullWithHelmet();
        player.setHealth(0);
        attempts.set(0);
        joins.deliver(player.getUniqueId());
        server.getScheduler().performOneTick();
        assertEquals(0, attempts.get());
        player.respawn();
        server.getScheduler().performTicks(2);
        assertEquals(1, attempts.get());
    }

    /** Losing the Crown in an event leaves its marker behind; it has to be cleared before the Crown can come back. */
    @Test void killerWhoLostTheCrownInAnEventHasThatClearedFirst() {
        var joins = new PaperCrownJoinRecovery(plugin, recovery, () -> true);
        PlayerMock holder = server.addPlayer();
        PlayerMock killer = server.addPlayer();
        var lost = UUID.randomUUID();
        var data = killer.getPersistentDataContainer();
        data.set(key("crown_exchange"), PersistentDataType.TAG_CONTAINER, data.getAdapterContext().newPersistentDataContainer());
        data.set(key("crown_reclaimed"), PersistentDataType.STRING, lost.toString());
        joins.afterSourceReleased(holder, key("crown_released"), "", Optional.of(killer.getUniqueId()));
        server.getScheduler().performOneTick();
        assertEquals(List.of(lost), clearances);
    }

    @Test void killerWithoutAnOldMarkerIsDeliveredAtOnce() {
        var joins = new PaperCrownJoinRecovery(plugin, recovery, () -> true);
        PlayerMock holder = server.addPlayer();
        PlayerMock killer = server.addPlayer();
        joins.afterSourceReleased(holder, key("crown_released"), "", Optional.of(killer.getUniqueId()));
        server.getScheduler().performOneTick();
        assertEquals(1, attempts.get());
        assertEquals(List.of(), clearances);
    }

    private static NamespacedKey key(String name) { return new NamespacedKey("enthusialoreitems", name); }

    @Test void deadRecipientIsNotDelivered() {
        var joins = new PaperCrownJoinRecovery(plugin, recovery, () -> true);
        joins.register();
        PlayerMock player = fullWithHelmet();
        player.setHealth(0);
        attempts.set(0);
        joins.deliver(player.getUniqueId());
        server.getScheduler().performOneTick();
        assertEquals(0, attempts.get());
    }
}
