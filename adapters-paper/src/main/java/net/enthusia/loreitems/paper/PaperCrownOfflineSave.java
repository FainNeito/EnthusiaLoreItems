package net.enthusia.loreitems.paper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.Arrays;
import java.util.UUID;
import net.enthusia.loreitems.application.CrownEquipmentRecovery;
import net.kyori.adventure.nbt.*;

/** Offline save exchange. The caller must hold login exclusion until both saved copies are verified. */
final class PaperCrownOfflineSave {
    private static final String PREFIX = "enthusialoreitems:";
    record Prepared(Path primary, byte[] primaryBefore, Path backup, byte[] backupBefore,
                    byte[] removed, byte[] crown, CrownEquipmentRecovery.Reclamation request) {}

    /** A Crown this save proves was placed. {@code original} is the sacrificed helmet of a first issue, null for a delivery. */
    record Placed(net.enthusia.loreitems.domain.ExclusiveCustodyReservation reservation, UUID definition, byte[] original) {}

    /** The save names exactly this unfinished exchange and wears its only Crown: the same proof a rejoining player gives. */
    static java.util.Optional<Placed> placed(Path directory, net.enthusia.loreitems.domain.ExclusiveCustodyReservation expected)
            throws IOException {
        var saved = decode(bytes(directory.resolve(expected.holderId() + ".dat")));
        verifyOwner(saved, expected.holderId());
        var markers = saved.getCompound("BukkitValues");
        var escrow = markers.getCompound(PREFIX+"crown_exchange");
        if (!unfinished(markers, escrow, expected)) return java.util.Optional.empty();
        UUID definition = onlyWornCrown(saved, expected.instanceId());
        if (definition == null || !awaitsConfirmation(markers, escrow, definition)) return java.util.Optional.empty();
        byte[] original = escrow.contains(PREFIX+"original") ? escrow.getByteArray(PREFIX+"original") : null;
        return java.util.Optional.of(new Placed(expected, definition, original));
    }

    private static boolean unfinished(CompoundBinaryTag markers, CompoundBinaryTag escrow,
            net.enthusia.loreitems.domain.ExclusiveCustodyReservation expected) {
        return names(escrow, expected) && !markers.contains(PREFIX+"crown_released") && !markers.contains(PREFIX+"crown_reclaimed");
    }

    /** The definition of this Crown when it is worn and is the save's only one, or null. */
    private static UUID onlyWornCrown(CompoundBinaryTag saved, UUID instance) {
        var head = saved.getCompound("equipment").getCompound("head");
        UUID definition = definitionOf(head, instance, 0);
        if (definition == null || !head.getString("id").equals("minecraft:netherite_helmet") || head.getInt("count") != 1) return null;
        return PaperCrownSavedPlayer.count(head, instance, definition, 0) == 1
                && PaperCrownSavedPlayer.count(saved, instance, definition, 0) == 1 ? definition : null;
    }

    /** A delivery names its Crown and has consumed the old helmet; a first issue still holds that helmet. */
    private static boolean awaitsConfirmation(CompoundBinaryTag markers, CompoundBinaryTag escrow, UUID definition) {
        boolean original = escrow.contains(PREFIX+"original");
        if (original == escrow.contains(PREFIX+"consumed")) return false;
        if (!markers.contains(PREFIX+"crown_incoming")) return original;
        return !original && definition.toString().equals(markers.getString(PREFIX+"crown_incoming"));
    }

    /** Neither loadable copy of the save has ever heard of this exchange or holds its Crown. */
    static boolean neverPlaced(Path directory, net.enthusia.loreitems.domain.ExclusiveCustodyReservation expected) throws IOException {
        Path backup = directory.resolve(expected.holderId() + ".dat_old");
        return absent(decode(bytes(directory.resolve(expected.holderId() + ".dat"))), expected)
                && (!Files.exists(backup) || absent(decode(bytes(backup)), expected));
    }

    private static boolean absent(CompoundBinaryTag saved, net.enthusia.loreitems.domain.ExclusiveCustodyReservation expected)
            throws IOException {
        verifyOwner(saved, expected.holderId());
        return !expected.operationId().toString().equals(saved.getCompound("BukkitValues")
                .getCompound(PREFIX+"crown_exchange").getString(PREFIX+"operation")) && !holds(saved, expected.instanceId(), 0);
    }

    private static boolean holds(BinaryTag tag, UUID instance, int depth) {
        if (depth > 64) throw new IllegalArgumentException("Nested save exceeds limit");
        if (tag instanceof CompoundBinaryTag compound) {
            if (Arrays.equals(PaperCrownSavedPlayer.bytes(instance), compound.getByteArray(PREFIX+"instance_id"))) return true;
            for (var entry : compound) if (holds(entry.getValue(), instance, depth + 1)) return true;
        } else if (tag instanceof ListBinaryTag list) {
            for (var entry : list) if (holds(entry, instance, depth + 1)) return true;
        }
        return false;
    }

    /** The definition written beside this instance in the item, or null. */
    private static UUID definitionOf(BinaryTag tag, UUID instance, int depth) {
        if (depth > 64) throw new IllegalArgumentException("Nested save exceeds limit");
        if (!(tag instanceof CompoundBinaryTag compound)) return null;
        if (Arrays.equals(PaperCrownSavedPlayer.bytes(instance), compound.getByteArray(PREFIX+"instance_id"))) {
            byte[] id = compound.getByteArray(PREFIX+"definition_id");
            if (id.length != 16) return null;
            var buffer = java.nio.ByteBuffer.wrap(id);
            return new UUID(buffer.getLong(), buffer.getLong());
        }
        for (var entry : compound) {
            UUID found = definitionOf(entry.getValue(), instance, depth + 1);
            if (found != null) return found;
        }
        return null;
    }

    private static boolean names(CompoundBinaryTag escrow, net.enthusia.loreitems.domain.ExclusiveCustodyReservation source) {
        return source.operationId().toString().equals(escrow.getString(PREFIX+"operation"))
                && source.instanceId().toString().equals(escrow.getString(PREFIX+"instance"))
                && source.holderId().toString().equals(escrow.getString(PREFIX+"holder"))
                && source.generation()==escrow.getLong(PREFIX+"generation",-1);
    }

    static Prepared prepare(Path directory, CrownEquipmentRecovery.Reclamation request) throws IOException {
        var source = request.source().reservation();
        Path primary = directory.resolve(source.holderId() + ".dat");
        Path backup = directory.resolve(source.holderId() + ".dat_old");
        byte[] before = bytes(primary);
        byte[] previous = Files.exists(backup) ? bytes(backup) : null;
        var saved = decode(before);
        verifyOwner(saved,source.holderId());
        var markers = saved.getCompound("BukkitValues");
        if (!escrowMatches(markers.getCompound(PREFIX+"crown_exchange"), request)
                || markers.contains(PREFIX+"crown_released") || markers.contains(PREFIX+"crown_incoming")
                && !request.source().definition().toString().equals(markers.getString(PREFIX+"crown_incoming")))
            throw new IOException("Offline custody marker mismatch");
        byte[] crown = equippedCrown(saved, markers, request);
        if (previous != null) verifyBackup(decode(previous), request);
        var equipment = saved.getCompound("equipment");
        // A resumed removal must preserve a subsequently equipped unrelated helmet.
        if (crown != null) equipment=equipment.remove("head");
        var changed = saved.put("equipment",equipment).put("BukkitValues",
                markers.remove(PREFIX+"crown_incoming").putString(PREFIX+"crown_reclaimed",request.operation().toString()));
        return new Prepared(primary,before,backup,previous,encode(changed),crown,request);
    }

    /**
     * The saved escrow names this exact committed exchange, and its sacrificed helmet is consumed or, when the holder left
     * before that was written, is the very helmet the committed receipt was made from.
     */
    private static boolean escrowMatches(CompoundBinaryTag escrow, CrownEquipmentRecovery.Reclamation request) {
        String digest = request.source().originalDigest();
        if (!names(escrow, request.source().reservation())) return false;
        boolean consumed = escrow.contains(PREFIX+"consumed");
        if (escrow.contains(PREFIX+"original")) return !consumed && digest.equals(sha256(escrow.getByteArray(PREFIX+"original")));
        return consumed && digest.equals(escrow.getString(PREFIX+"consumed"));
    }

    /** The encoded equipped Crown to remove, or null when an earlier attempt already removed it from this save. */
    private static byte[] equippedCrown(CompoundBinaryTag saved, CompoundBinaryTag markers, CrownEquipmentRecovery.Reclamation request)
            throws IOException {
        var source = request.source().reservation();
        int count = PaperCrownSavedPlayer.count(saved,source.instanceId(),request.source().definition(),0);
        boolean removed = request.operation().toString().equals(markers.getString(PREFIX+"crown_reclaimed"));
        if (count == 1 && !removed && !request.held()) {
            var head = saved.getCompound("equipment").getCompound("head");
            if (!head.getString("id").equals("minecraft:netherite_helmet") || head.getInt("count")!=1
                    || PaperCrownSavedPlayer.count(head,source.instanceId(),request.source().definition(),0)!=1)
                throw new IOException("Offline Crown is not uniquely equipped");
            return encode(CompoundBinaryTag.builder().put(head).putInt("DataVersion",saved.getInt("DataVersion")).build());
        }
        if (count != 0 || !removed) throw new IOException("Offline Crown location is uncertain");
        return null;
    }

    private static void verifyBackup(CompoundBinaryTag prior, CrownEquipmentRecovery.Reclamation request) throws IOException {
        var source = request.source().reservation();
        verifyOwner(prior,source.holderId());
        if (PaperCrownSavedPlayer.count(prior,source.instanceId(),request.source().definition(),0)>1)
            throw new IOException("Duplicate Crown in backup player save");
    }

    static void apply(Prepared prepared, Path evidence) throws IOException {
        if (!Arrays.equals(prepared.primaryBefore(),bytes(prepared.primary()))
                || !Arrays.equals(prepared.backupBefore(),Files.exists(prepared.backup()) ? bytes(prepared.backup()) : null))
            throw new IOException("Offline player save changed before exchange");
        Files.createDirectories(evidence);
        preserve(evidence,prepared.primaryBefore());
        if(prepared.backupBefore()!=null) preserve(evidence,prepared.backupBefore());
        // Replace fallback first. A restart between writes still has the original in the primary file and escrow.
        replace(prepared.backup(),prepared.removed());
        replace(prepared.primary(),prepared.removed());
        if (!Arrays.equals(prepared.removed(),bytes(prepared.primary()))
                || !Arrays.equals(prepared.removed(),bytes(prepared.backup())))
            throw new IOException("Offline save readback mismatch");
    }

    private static String sha256(byte[] bytes) {
        try { return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch(java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static void preserve(Path directory, byte[] bytes) throws IOException {
        Path file=directory.resolve(sha256(bytes)+".dat.evidence");
        if(Files.exists(file)) {
            if(!Arrays.equals(bytes,Files.readAllBytes(file))) throw new IOException("Evidence collision");
        } else {
            Files.write(file,bytes,StandardOpenOption.CREATE_NEW);
            try(var channel=FileChannel.open(file,StandardOpenOption.WRITE)){channel.force(true);}
        }
    }

    /** A failed write or move removes its temporary sibling so no partial copy is left beside the save. */
    static void replace(Path target, byte[] bytes) throws IOException {
        Path temporary=target.resolveSibling(target.getFileName()+".crown-"+UUID.randomUUID()+".tmp");
        Files.write(temporary,bytes,StandardOpenOption.CREATE_NEW);
        try {
            try(var channel=FileChannel.open(temporary,StandardOpenOption.WRITE)){channel.force(true);}
            Files.move(temporary,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException failure) {
            try { Files.deleteIfExists(temporary); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private static byte[] bytes(Path file) throws IOException {
        if(Files.isSymbolicLink(file) || !Files.isRegularFile(file) || Files.size(file)>8388608)
            throw new IOException("Player save unavailable or unsafe");
        return Files.readAllBytes(file);
    }
    private static CompoundBinaryTag decode(byte[] bytes) throws IOException {
        return BinaryTagIO.reader(8388608).read(new ByteArrayInputStream(bytes),BinaryTagIO.Compression.GZIP);
    }
    private static byte[] encode(CompoundBinaryTag value) throws IOException {
        var output=new ByteArrayOutputStream();
        BinaryTagIO.writer().write(value,output,BinaryTagIO.Compression.GZIP);
        if(output.size()>8388608) throw new IOException("Player save exceeds limit");
        return output.toByteArray();
    }
    private static void verifyOwner(CompoundBinaryTag saved, UUID owner) throws IOException {
        int[] expected={(int)(owner.getMostSignificantBits()>>>32),(int)owner.getMostSignificantBits(),
                (int)(owner.getLeastSignificantBits()>>>32),(int)owner.getLeastSignificantBits()};
        if(!Arrays.equals(expected,saved.getIntArray("UUID")) || !saved.contains("Inventory") || saved.getInt("DataVersion")<=0)
            throw new IOException("Offline player identity mismatch");
    }
}
