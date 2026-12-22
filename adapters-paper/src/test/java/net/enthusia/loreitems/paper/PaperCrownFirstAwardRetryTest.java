package net.enthusia.loreitems.paper;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import net.enthusia.loreitems.application.MetricsPort;
import net.enthusia.loreitems.domain.ExclusiveCustodyReservation;
import net.enthusia.loreitems.sqlite.BoundedDatabaseExecutor;
import net.enthusia.loreitems.sqlite.MigrationRunner;
import net.enthusia.loreitems.sqlite.SQLiteCrownHelmetEvidenceStore;
import net.enthusia.loreitems.sqlite.SQLiteStorageRuntime;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;

/** A win that is interrupted before the Crown is placed must not lock the only Crown in review. */
class PaperCrownFirstAwardRetryTest {
    @Test void interruptedAwardIsWithdrawnAndTheSameWinCanBeRetried(@TempDir Path temp) throws Exception {
        var server = MockBukkit.mock();
        var factory = PaperCrownHelmetSqliteIntegrationTest.fixture(temp, null);
        var metrics = MetricsPort.noOp();
        var storage = new SQLiteStorageRuntime(factory, new MigrationRunner(),
                new BoundedDatabaseExecutor("crown-first-retry", 16, metrics), metrics);
        try {
            storage.start().toCompletableFuture().join();
            var admission = new SQLiteCrownHelmetEvidenceStore(storage);
            var player = server.addPlayer();
            var guard = new PaperItemCodecThreadGuard(() -> true);
            var request = new ExclusiveCustodyReservation(UUID.randomUUID(), UUID.randomUUID(), player.getUniqueId(),
                    1, ExclusiveCustodyReservation.State.RESERVED);
            var definition = UUID.randomUUID();
            var template = new PaperItemTemplateCodec(guard).encode(ItemStack.of(Material.NETHERITE_HELMET));
            PaperCrownSlotExchangeTest.registerProvider(factory, definition, template, null, player.getUniqueId());
            player.getInventory().setHelmet(ItemStack.of(Material.DIAMOND_HELMET));
            var exchange = new PaperCrownSlotExchange(guard);
            var callbacks = new LinkedBlockingQueue<Runnable>();
            var staging = new PaperCrownSlotExchange.Staging(admission, new PaperCrownPreparationFence(guard),
                    MockBukkit.createMockPlugin(), callbacks::add);

            var interrupted = exchange.stageFirst(player, request, definition, 1, template, staging);
            var late = callbacks.poll(10, TimeUnit.SECONDS);
            assertNotNull(late);
            player.getInventory().setHelmet(ItemStack.of(Material.IRON_HELMET));
            late.run();
            assertEquals(PaperCrownSlotExchange.Result.HELD, interrupted.toCompletableFuture().join());
            awaitCustodyRows(factory, 0);
            assertTrue(exchange.neverPlaced(player, request, definition));
            // Nothing is left of the interrupted attempt, so an absent winner's claim may be given up.
            assertFalse(admission.hasFirstIssue(request.operationId(), request.instanceId()).toCompletableFuture().join());

            var retried = exchange.stageFirst(player, request, definition, 1, template, staging);
            var callback = callbacks.poll(10, TimeUnit.SECONDS);
            assertNotNull(callback);
            callback.run();
            assertEquals(PaperCrownSlotExchange.Result.STAGED, retried.toCompletableFuture().join());
            assertFalse(exchange.neverPlaced(player, request, definition));
            awaitCustodyRows(factory, 1);
            assertTrue(admission.hasFirstIssue(request.operationId(), request.instanceId()).toCompletableFuture().join());

            // Once equipped, the reservation can never be withdrawn, so a second Crown can never be issued.
            assertTrue(admission.confirmLoaded(request, definition, ItemStack.of(Material.IRON_HELMET).serializeAsBytes())
                    .toCompletableFuture().join().isPresent());
            assertFalse(admission.releaseUnplacedFirstIssue(request).toCompletableFuture().join());
            awaitCustodyRows(factory, 1);
        } finally {
            storage.close(Duration.ofSeconds(5));
            MockBukkit.unmock();
        }
    }

    private static void awaitCustodyRows(net.enthusia.loreitems.sqlite.SQLiteConnectionFactory factory, int expected) throws Exception {
        int found = -1;
        for (int attempt = 0; attempt < 100 && found != expected; attempt++) {
            if (attempt > 0) Thread.sleep(50);
            try (var c = factory.open(); var s = c.createStatement();
                 var rows = s.executeQuery("SELECT (SELECT COUNT(*) FROM crown_custody)+(SELECT COUNT(*) FROM lore_instances)")) {
                rows.next();
                found = rows.getInt(1) / 2;
            }
        }
        assertEquals(expected, found);
    }
}
