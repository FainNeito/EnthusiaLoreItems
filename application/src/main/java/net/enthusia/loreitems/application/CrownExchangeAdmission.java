package net.enthusia.loreitems.application;

import java.util.concurrent.CompletionStage;
import net.enthusia.loreitems.domain.ExclusiveCustodyReservation;

/** Only a newly committed reservation and original-helmet record may admit the inventory step. */
public interface CrownExchangeAdmission {
    default CompletionStage<Boolean> reserveFirstIssue(ExclusiveCustodyReservation request, java.util.UUID definition,
            long revision, EncodedItemTemplate template, byte[] original) {
        return java.util.concurrent.CompletableFuture.completedFuture(false);
    }
    /**
     * Undoes a first-issue reservation whose Crown was never placed on the player, so the same win can be retried.
     * The caller must have proved that nothing was placed. Anything already equipped or in review is left alone.
     */
    default CompletionStage<Boolean> releaseUnplacedFirstIssue(ExclusiveCustodyReservation request) {
        return java.util.concurrent.CompletableFuture.completedFuture(false);
    }
    /** Whether any trace of a first issue under this operation exists. Unknown counts as yes. */
    default CompletionStage<Boolean> hasFirstIssue(java.util.UUID operation, java.util.UUID instance) {
        return java.util.concurrent.CompletableFuture.completedFuture(true);
    }
    CompletionStage<Boolean> hold(ExclusiveCustodyReservation request);
    CompletionStage<Boolean> admit(ExclusiveCustodyReservation request, java.util.UUID definition, boolean empty, byte[] original);
}
