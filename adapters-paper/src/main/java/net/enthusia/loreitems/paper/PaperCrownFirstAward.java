package net.enthusia.loreitems.paper;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.enthusia.loreitems.api.v1.CrownFirstAwardV1;
import net.enthusia.loreitems.application.CrownExchangeAdmission;
import net.enthusia.loreitems.application.DefinitionRepository;
import net.enthusia.loreitems.application.EncodedItemTemplate;
import net.enthusia.loreitems.domain.ExclusiveCustodyReservation;
import net.enthusia.loreitems.domain.LoreDefinitionId;
import net.enthusia.loreitems.domain.TemplateRevision;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

public final class PaperCrownFirstAward implements CrownFirstAwardV1 {
    private final Plugin plugin;
    private final DefinitionRepository definitions;
    private final CrownExchangeAdmission admission;
    private final BooleanSupplier active;
    private final LoreDefinitionId definition;
    private final TemplateRevision revision;
    private final PaperItemCodecThreadGuard guard = PaperItemCodecThreadGuard.system();
    private final PaperCrownPreparationFence fence = new PaperCrownPreparationFence(guard);
    private final Consumer<UUID> confirmEquipped;
    private final Set<UUID> inFlight = ConcurrentHashMap.newKeySet();

    /** {@code confirmEquipped} commits a staged Crown from the winner's save while they stay online. */
    public PaperCrownFirstAward(Plugin plugin, DefinitionRepository definitions, CrownExchangeAdmission admission,
            BooleanSupplier active, UUID definition, long revision, Consumer<UUID> confirmEquipped) {
        this.plugin = plugin;
        this.definitions = definitions;
        this.admission = admission;
        this.active = active;
        this.definition = new LoreDefinitionId(definition);
        this.revision = new TemplateRevision(revision);
        this.confirmEquipped = confirmEquipped;
    }

    /** A false result with nothing placed leaves no reservation behind, so the same match may be submitted again. */
    @Override
    public CompletionStage<Boolean> stageVerifiedWinner(UUID match, UUID winner) {
        guard.requirePrimaryThread();
        var player = plugin.getServer().getPlayer(winner);
        if (!active.getAsBoolean() || player == null || player.isDead() || !inFlight.add(winner))
            return CompletableFuture.completedFuture(false);
        CompletionStage<Boolean> attempt;
        try {
            attempt = stage(match, player);
        } catch (RuntimeException failure) {
            attempt = CompletableFuture.failedFuture(failure);
        }
        return attempt.whenComplete((staged, failure) -> inFlight.remove(winner));
    }

    @Override
    public CompletionStage<Boolean> neverStarted(UUID match, UUID winner) {
        guard.requirePrimaryThread();
        if (!active.getAsBoolean() || inFlight.contains(winner)) return CompletableFuture.completedFuture(false);
        return admission.hasFirstIssue(match, instanceFor(match)).thenApply(started -> !started);
    }

    private static UUID instanceFor(UUID match) {
        return UUID.nameUUIDFromBytes(("loreitems:first-crown:" + match).getBytes(StandardCharsets.UTF_8));
    }

    private CompletionStage<Boolean> stage(UUID match, Player player) {
        UUID winner = player.getUniqueId();
        Executor primary = task -> plugin.getServer().getScheduler().runTask(plugin, task);
        var instance = instanceFor(match);
        var request = new ExclusiveCustodyReservation(match, instance, winner, 1, ExclusiveCustodyReservation.State.RESERVED);
        var exchange = new PaperCrownSlotExchange(guard);
        if (!exchange.neverPlaced(player, request, definition.value())) return CompletableFuture.completedFuture(false);
        // A crash or lost session can leave this exact reservation behind without a Crown; withdraw it before retrying.
        return admission.releaseUnplacedFirstIssue(request).thenCompose(ignored -> definitions.findRevision(definition, revision))
                .thenComposeAsync(row -> {
            if (row.isEmpty() || !active.getAsBoolean() || player.isDead() || plugin.getServer().getPlayer(winner) != player)
                return CompletableFuture.completedFuture(false);
            var record = row.orElseThrow();
            var template = new EncodedItemTemplate(record.codecVersion(), record.templateBlob());
            return exchange.stageFirst(player, request, definition.value(), revision.value(),
                    template, new PaperCrownSlotExchange.Staging(admission, fence, plugin, primary)).thenApply(result -> {
                if (result != PaperCrownSlotExchange.Result.STAGED) return false;
                player.saveData();
                plugin.getServer().getScheduler().runTaskLater(plugin, () -> confirmEquipped.accept(winner), 20L);
                return true;
            });
        }, primary);
    }
}
