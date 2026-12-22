package net.enthusia.loreitems.paper;

import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import net.enthusia.loreitems.application.CrownEquipmentRecovery;
import net.enthusia.loreitems.application.CrownExchangeAdmission;
import net.enthusia.loreitems.domain.ExclusiveCustodyReservation;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.plugin.Plugin;

/** Owns login exclusion and the bounded offline save worker for a single Crown. */
public final class PaperCrownOfflineReclaimer implements Listener, AutoCloseable {
    private static final net.kyori.adventure.text.Component WAIT = net.kyori.adventure.text.Component.text(
            "Crown recovery is checking your saved inventory. Please try again shortly.");
    private final Plugin plugin;
    private final BooleanSupplier active;
    private final Set<UUID> blocked=ConcurrentHashMap.newKeySet();
    private final Set<UUID> running=ConcurrentHashMap.newKeySet();
    private final ExecutorService worker=Executors.newSingleThreadExecutor(task -> {
        Thread thread=new Thread(task,"crown-offline-save"); thread.setDaemon(true); return thread;
    });
    private final Object writeLock=new Object();
    private volatile boolean ready;
    private volatile boolean closed;
    private CrownEquipmentRecovery recovery;
    private CrownExchangeAdmission admission;

    public PaperCrownOfflineReclaimer(Plugin plugin, BooleanSupplier active) {
        this.plugin=plugin; this.active=active;
        plugin.getServer().getPluginManager().registerEvents(this,plugin);
    }
    @EventHandler(priority=EventPriority.HIGHEST)
    public void prelogin(AsyncPlayerPreLoginEvent event) {
        if(!ready || blocked.contains(event.getUniqueId())) event.disallow(
                AsyncPlayerPreLoginEvent.Result.KICK_OTHER,WAIT);
    }
    @EventHandler(priority=EventPriority.HIGHEST)
    public void login(io.papermc.paper.event.connection.PlayerConnectionValidateLoginEvent event) {
        UUID holder = switch(event.getConnection()) {
            case io.papermc.paper.connection.PlayerLoginConnection connection -> connection.getAuthenticatedProfile().getId();
            case io.papermc.paper.connection.PlayerConfigurationConnection connection -> connection.getProfile().getId();
            case io.papermc.paper.connection.PlayerGameConnection connection -> connection.getPlayer().getUniqueId();
            default -> null;
        };
        if(!ready || (holder == null ? !blocked.isEmpty() : blocked.contains(holder))) event.kickMessage(WAIT);
    }
    public void start(CrownEquipmentRecovery recovery, CrownExchangeAdmission admission) {
        this.recovery=recovery; this.admission=admission;
        // Nobody can log in yet, so an exchange cut off by a crash is settled from the save before anything else moves.
        settleAbsent(true).handle((settled,error) -> { if(error!=null) reportUnsettled(error); return null; })
                .thenCompose(ignored -> recovery.inspectCustody()).whenComplete((snapshot,error) -> onMain(() -> {
            if(error!=null) { report(error); return; }
            snapshot.filter(value -> value.reclamationOperation().isPresent() && value.transfer().isEmpty()).ifPresent(value -> reclaim(value.recordedHolder()));
            ready=true;
        }));
    }
    /** Someone who leaves before their new Crown is confirmed has it confirmed from their save instead. */
    @EventHandler(priority=EventPriority.MONITOR)
    public void quit(PlayerQuitEvent event) {
        if(closed || recovery==null || !active.getAsBoolean() || !unfinished(event.getPlayer().getPersistentDataContainer())) return;
        plugin.getServer().getScheduler().runTaskLater(plugin,() -> {
            if(!closed && active.getAsBoolean()) settleAbsent(false).exceptionally(error -> { reportUnsettled(error); return false; });
        },20L);
    }
    private static boolean unfinished(org.bukkit.persistence.PersistentDataContainer data) {
        var escrow=data.get(new org.bukkit.NamespacedKey("enthusialoreitems","crown_exchange"),org.bukkit.persistence.PersistentDataType.TAG_CONTAINER);
        return escrow!=null && (data.has(new org.bukkit.NamespacedKey("enthusialoreitems","crown_incoming"))
                || escrow.has(new org.bukkit.NamespacedKey("enthusialoreitems","original")));
    }
    /**
     * Finishes the exchange an absent player left unconfirmed. Only their own save decides: a worn Crown is confirmed, which
     * a rejoin at the same moment merely repeats. With {@code sealed} logins, one that never reached them is undone.
     */
    private CompletionStage<Boolean> settleAbsent(boolean sealed) {
        if(!PaperCrownSavedPlayer.SHARED_PLAYER_LAYOUT.contains(plugin.getServer().getMinecraftVersion()))
            return CompletableFuture.completedFuture(false);
        return recovery.inspectCustody().thenCompose(snapshot -> {
            var expected=snapshot.flatMap(PaperCrownOfflineReclaimer::unconfirmed);
            if(expected.isEmpty()) return CompletableFuture.completedFuture(false);
            var directory=new CompletableFuture<Path>();
            onMain(() -> {
                try {
                    directory.complete(plugin.getServer().getPlayer(expected.get().holderId())!=null ? null
                            : PaperCrownSavedPlayer.playerDirectory(plugin.getServer().getWorlds().getFirst().getWorldFolder().toPath(),
                                    plugin.getServer().getMinecraftVersion()));
                } catch(RuntimeException unknown) { directory.completeExceptionally(unknown); }
            });
            return directory.thenComposeAsync(path -> path==null ? CompletableFuture.completedFuture(false)
                    : settle(path,expected.get(),snapshot.get().state().equals("RESERVED"),sealed),worker);
        });
    }
    /** The exchange waiting for its player's confirmation: a first issue, or a grant already claimed for delivery. */
    private static java.util.Optional<ExclusiveCustodyReservation> unconfirmed(CrownEquipmentRecovery.Inspection custody) {
        if(custody.state().equals("RESERVED")) return java.util.Optional.of(new ExclusiveCustodyReservation(custody.operation(),
                custody.instance(),custody.recordedHolder(),custody.generation(),ExclusiveCustodyReservation.State.RESERVED));
        if(!custody.state().equals("EQUIPPED")) return java.util.Optional.empty();
        return custody.transfer().filter(CrownEquipmentRecovery.PendingTransfer::sourceReleased).flatMap(transfer ->
                transfer.deliveryOperation().map(delivery -> new ExclusiveCustodyReservation(delivery,custody.instance(),
                        transfer.recipient(),Math.incrementExact(custody.generation()),ExclusiveCustodyReservation.State.RESERVED)));
    }
    private CompletionStage<Boolean> settle(Path directory, ExclusiveCustodyReservation expected, boolean firstIssue, boolean sealed) {
        try {
            var placed=PaperCrownOfflineSave.placed(directory,expected);
            if(placed.isPresent()) {
                var crown=placed.get();
                if(firstIssue!=(crown.original()!=null)) return CompletableFuture.completedFuture(false);
                return note((firstIssue ? recovery.confirmLoaded(expected,crown.definition(),crown.original()).thenApply(java.util.Optional::isPresent)
                        : recovery.commitSuccessor(expected,crown.definition())),"Crown confirmed from the save of absent player ",expected);
            }
            if(!sealed || !PaperCrownOfflineSave.neverPlaced(directory,expected)) return CompletableFuture.completedFuture(false);
            // Only the destination identifies a grant being returned.
            return note(firstIssue ? admission.releaseUnplacedFirstIssue(expected)
                    : recovery.returnUnequippedGrant(new CrownEquipmentRecovery.Delivery(expected,null,new byte[0])),
                    "Unplaced Crown delivery undone for absent player ",expected);
        } catch(Exception error) { return CompletableFuture.failedFuture(error); }
    }
    private CompletionStage<Boolean> note(CompletionStage<Boolean> change, String message, ExclusiveCustodyReservation exchange) {
        return change.thenApply(done -> { if(done) plugin.getLogger().info(message + exchange.holderId()); return done; });
    }
    private void reportUnsettled(Throwable error) {
        plugin.getLogger().log(java.util.logging.Level.WARNING,"Unconfirmed Crown left as it is until its player returns",error);
    }
    /** Must run on the server thread, so the offline check and login exclusion are established together. */
    public void reclaim(UUID holder) {
        if(closed || !active.getAsBoolean() || recovery==null || plugin.getServer().getPlayer(holder)!=null) return;
        blocked.add(holder);
        if(!running.add(holder)) return;
        if(!PaperCrownSavedPlayer.SHARED_PLAYER_LAYOUT.contains(plugin.getServer().getMinecraftVersion())) {
            running.remove(holder);
            report(new IllegalStateException("Offline Crown removal requires a verified Paper save layout"));
            return;
        }
        Path directory=PaperCrownSavedPlayer.playerDirectory(
                plugin.getServer().getWorlds().getFirst().getWorldFolder().toPath(),plugin.getServer().getMinecraftVersion());
        recovery.inspectCustody().thenCompose(snapshot -> {
            // A recipient grant owns the next step, including when the former holder wins again.
            // Blocking that login would prevent incoming-save recovery after a crash.
            if(snapshot.filter(value -> value.transfer().isPresent()).isPresent()) return CompletableFuture.completedFuture(true);
            return recovery.findReclamation(holder).thenCompose(found -> found.isEmpty()
                    ? CompletableFuture.completedFuture(false) : removeOffline(directory, found.get()));
        }).whenComplete((complete,error) -> onMain(() -> finishReclaim(holder, complete, error)));
    }
    private CompletionStage<Boolean> removeOffline(Path directory, CrownEquipmentRecovery.Reclamation request) {
        return CompletableFuture.supplyAsync(() -> {
            try { return PaperCrownOfflineSave.prepare(directory,request); }
            catch(Exception error) { throw new CompletionException(error); }
        },worker).thenCompose(prepared -> stage(prepared).thenCompose(staged -> staged
                ? applyAndConfirm(prepared, request) : CompletableFuture.completedFuture(false)));
    }
    private CompletionStage<Boolean> applyAndConfirm(PaperCrownOfflineSave.Prepared prepared, CrownEquipmentRecovery.Reclamation request) {
        return CompletableFuture.supplyAsync(() -> applySave(prepared, request),worker)
                .thenCompose(saved -> saved ? recovery.confirmReclamation(request) : CompletableFuture.completedFuture(false));
    }
    private boolean applySave(PaperCrownOfflineSave.Prepared prepared, CrownEquipmentRecovery.Reclamation request) {
        synchronized(writeLock) {
            if(closed || !active.getAsBoolean()) return false;
            try {
                PaperCrownOfflineSave.apply(prepared,plugin.getDataFolder().toPath()
                        .resolve("crown-save-evidence").resolve(request.operation().toString()));
                return true;
            } catch(Exception error) { throw new CompletionException(error); }
        }
    }
    private void finishReclaim(UUID holder, Boolean complete, Throwable error) {
        running.remove(holder);
        if(error==null && Boolean.TRUE.equals(complete)) {
            blocked.remove(holder);
            plugin.getLogger().info("Offline Crown removal confirmed for " + holder);
        } else report(error==null ? new IllegalStateException("Offline Crown removal requires review for " + holder) : error);
    }
    private CompletionStage<Boolean> stage(PaperCrownOfflineSave.Prepared prepared) {
        if(prepared.crown()==null) return CompletableFuture.completedFuture(true);
        var result=new CompletableFuture<Boolean>();
        onMain(() -> stageOnMain(prepared, result));
        return result;
    }
    private void stageOnMain(PaperCrownOfflineSave.Prepared prepared, CompletableFuture<Boolean> result) {
        if(closed || !active.getAsBoolean() || plugin.getServer().getPlayer(prepared.request().source().reservation().holderId())!=null) {
            result.complete(false); return;
        }
        try {
            var item=org.bukkit.inventory.ItemStack.deserializeBytes(prepared.crown());
            var identity=new PaperItemIdentityCodec(PaperItemCodecThreadGuard.system()).readIdentity(item);
            var source=prepared.request().source();
            if(!PaperCrownSlotExchange.singleNetheriteHelmet(item)
                    || !PaperCrownSlotExchange.tracksRequest(identity, source.reservation(), source.definition())) {
                result.complete(false); return;
            }
            recovery.stageReclamation(prepared.request(),item.serializeAsBytes()).whenComplete((staged,error) -> {
                if(error!=null) result.completeExceptionally(error); else result.complete(staged);
            });
        } catch(Exception error) { result.completeExceptionally(error); }
    }
    private void onMain(Runnable task) {
        if(!closed && active.getAsBoolean()) plugin.getServer().getScheduler().runTask(plugin,task);
    }
    private void report(Throwable error) {
        plugin.getLogger().log(java.util.logging.Level.WARNING,"Offline Crown recovery held; login protection remains active",error);
    }
    @Override public void close() {
        synchronized(writeLock) { closed=true; }
        worker.shutdownNow();
    }
}
