package net.enthusia.loreitems.paper;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import net.enthusia.loreitems.application.LoreItemIdentity;
import net.enthusia.loreitems.application.TrackingObservationUseCase;
import net.enthusia.loreitems.application.TrackingObservationUseCase.EvidenceMode;
import net.enthusia.loreitems.domain.LoreDefinitionId;
import net.enthusia.loreitems.domain.LoreInstanceId;
import net.enthusia.loreitems.domain.TemplateRevision;
import org.bukkit.ExplosionResult;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ItemFrame;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

class PaperReleasedItemsTest {
    private static final LoreItemIdentity IDENTITY = new LoreItemIdentity(
            new LoreDefinitionId(UUID.fromString("11111111-1111-1111-1111-111111111111")),
            new LoreInstanceId(UUID.fromString("22222222-2222-2222-2222-222222222222")),
            new TemplateRevision(1));

    private final List<TrackingObservationUseCase.Request> observed = new CopyOnWriteArrayList<>();
    private ServerMock server;
    private WorldMock world;
    private PaperPhysicalTrackingListener listener;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        world = server.addSimpleWorld("world");
        listener = new PaperPhysicalTrackingListener(
                MockBukkit.createMockPlugin(),
                () -> request -> {
                    observed.add(request);
                    return CompletableFuture.completedFuture(TrackingObservationUseCase.Result.of(
                            TrackingObservationUseCase.Status.RECORDED, "ok"));
                },
                () -> 8,
                net.enthusia.loreitems.application.MetricsPort.noOp());
        listener.start();
    }

    @AfterEach
    void tearDown() {
        listener.close();
        MockBukkit.unmock();
    }

    @Test
    void dropFromAnExplodedContainerIsAMove() {
        Block block = world.getBlockAt(1, 64, 1);
        block.setType(Material.CHEST);
        ((Container) block.getState(false)).getInventory().setItem(0, trackedItem());

        server.getPluginManager().callEvent(new BlockExplodeEvent(
                block, block.getState(), List.of(world.getBlockAt(1, 60, 1), block), 1F, ExplosionResult.DESTROY));

        assertEquals(EvidenceMode.AUTHORITATIVE_TRANSITION, dropMode());
    }

    @Test
    void dropFromABrokenFrameIsAMove() {
        ItemFrame frame = (ItemFrame) world.spawnEntity(new Location(world, 3, 64, 3), EntityType.ITEM_FRAME);
        frame.setItem(trackedItem());

        server.getPluginManager().callEvent(
                new HangingBreakEvent(frame, HangingBreakEvent.RemoveCause.PHYSICS));

        assertEquals(EvidenceMode.AUTHORITATIVE_TRANSITION, dropMode());
    }

    @Test
    void unexplainedOrLateDropIsStillCheckedForDuplicates() {
        assertEquals(EvidenceMode.RECONCILIATION, dropMode());

        ItemFrame frame = (ItemFrame) world.spawnEntity(new Location(world, 3, 64, 3), EntityType.ITEM_FRAME);
        frame.setItem(trackedItem());
        server.getPluginManager().callEvent(
                new HangingBreakEvent(frame, HangingBreakEvent.RemoveCause.PHYSICS));
        server.getScheduler().performOneTick();

        assertEquals(EvidenceMode.RECONCILIATION, dropMode());
    }

    private EvidenceMode dropMode() {
        observed.clear();
        world.dropItem(new Location(world, 1, 64, 1), trackedItem());
        return observed.stream().filter(request -> "item-spawn".equals(request.source()))
                .reduce((first, second) -> second).orElseThrow().mode();
    }

    private static ItemStack trackedItem() {
        return new PaperItemIdentityCodec().writeIdentity(ItemStack.of(Material.DIAMOND_SWORD), IDENTITY);
    }
}
