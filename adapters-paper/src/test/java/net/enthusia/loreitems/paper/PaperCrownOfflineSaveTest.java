package net.enthusia.loreitems.paper;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import net.enthusia.loreitems.application.CrownEquipmentRecovery;
import net.enthusia.loreitems.domain.ExclusiveCustodyReservation;
import net.kyori.adventure.nbt.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PaperCrownOfflineSaveTest {
    @TempDir Path directory;
    final UUID holder=UUID.randomUUID();
    final UUID instance=UUID.randomUUID();
    final UUID definition=UUID.randomUUID();
    final UUID source=UUID.randomUUID();
    final UUID operation=UUID.randomUUID();
    final String prefix="enthusialoreitems:";
    CrownEquipmentRecovery.Reclamation request() {
        return new CrownEquipmentRecovery.Reclamation(operation,new CrownEquipmentRecovery.Receipt(
                new ExclusiveCustodyReservation(source,instance,holder,2,ExclusiveCustodyReservation.State.RESERVED),
                definition,"consumed-digest"),false);
    }
    CompoundBinaryTag save() {
        var identity=CompoundBinaryTag.builder().putByteArray(prefix+"instance_id",uuidBytes(instance))
                .putByteArray(prefix+"definition_id",uuidBytes(definition)).build();
        var head=CompoundBinaryTag.builder().putString("id","minecraft:netherite_helmet").putInt("count",1)
                .put("components",CompoundBinaryTag.builder().put("minecraft:custom_data",
                        CompoundBinaryTag.builder().put("PublicBukkitValues",identity).build()).build()).build();
        var escrow=CompoundBinaryTag.builder().putString(prefix+"operation",source.toString())
                .putString(prefix+"instance",instance.toString()).putString(prefix+"holder",holder.toString())
                .putLong(prefix+"generation",2).putString(prefix+"consumed","consumed-digest").build();
        return CompoundBinaryTag.builder().putIntArray("UUID",new int[]{(int)(holder.getMostSignificantBits()>>>32),
                (int)holder.getMostSignificantBits(),(int)(holder.getLeastSignificantBits()>>>32),(int)holder.getLeastSignificantBits()})
                .putInt("DataVersion",4903).put("Inventory",ListBinaryTag.empty()).putString("unrelated","preserved")
                .put("equipment",CompoundBinaryTag.builder().put("head",head).build())
                .put("BukkitValues",CompoundBinaryTag.builder().put(prefix+"crown_exchange",escrow).build()).build();
    }
    Path primary(){return directory.resolve(holder+".dat");}
    Path backup(){return directory.resolve(holder+".dat_old");}
    void write(Path file,CompoundBinaryTag value) throws Exception {BinaryTagIO.writer().write(value,file,BinaryTagIO.Compression.GZIP);}
    @Test void failedReplaceLeavesNoTemporaryCopyBesideTheSave() throws Exception {
        Path target=directory.resolve(holder+".dat");
        Files.createDirectories(target.resolve("occupied"));
        assertThrows(java.io.IOException.class, () -> PaperCrownOfflineSave.replace(target,new byte[]{1,2,3}));
        try (var siblings=Files.list(directory)) {
            assertTrue(siblings.noneMatch(path -> path.getFileName().toString().contains(".crown-")));
        }
    }
    @Test void removesBothLoadableCopiesAndPreservesOriginalEvidenceAndUnrelatedData() throws Exception {        write(primary(),save());write(backup(),save().putInt("older",1));
        byte[] original=Files.readAllBytes(primary());
        var prepared=PaperCrownOfflineSave.prepare(directory,request());
        assertNotNull(prepared.crown());
        PaperCrownOfflineSave.apply(prepared,directory.resolve("evidence"));
        assertArrayEquals(Files.readAllBytes(primary()),Files.readAllBytes(backup()));
        var after=PaperCrownSavedPlayer.read(primary());
        assertEquals(0,PaperCrownSavedPlayer.count(after,instance,definition,0));
        assertEquals("preserved",after.getString("unrelated"));
        try(var files=Files.list(directory.resolve("evidence"))) {
            assertTrue(files.anyMatch(file->{try{return Arrays.equals(original,Files.readAllBytes(file));}catch(Exception e){return false;}}));
        }
        assertNull(PaperCrownOfflineSave.prepare(directory,request()).crown());
    }
    @Test void changedSaveBeforeWriteIsNeverOverwritten() throws Exception {
        write(primary(),save());var prepared=PaperCrownOfflineSave.prepare(directory,request());
        write(primary(),save().putInt("changed",1));
        assertThrows(java.io.IOException.class,()->PaperCrownOfflineSave.apply(prepared,directory.resolve("evidence")));
        assertEquals(1,PaperCrownSavedPlayer.read(primary()).getInt("changed"));
        assertFalse(Files.exists(backup()));
    }
    @Test void wrongOwnerAndDuplicateAndUncommittedHelmetAreHeld() throws Exception {
        write(primary(),save().putIntArray("UUID",new int[]{0,0,0,0}));
        assertThrows(java.io.IOException.class,()->PaperCrownOfflineSave.prepare(directory,request()));
        write(primary(),save().put("Inventory",ListBinaryTag.from(List.of(save().getCompound("equipment").getCompound("head")))));
        assertThrows(java.io.IOException.class,()->PaperCrownOfflineSave.prepare(directory,request()));
        var saved=save();var markers=saved.getCompound("BukkitValues");
        write(primary(),saved.put("BukkitValues",markers.put(prefix+"crown_exchange",markers.getCompound(prefix+"crown_exchange").putByteArray(prefix+"original",new byte[]{1}))));
        assertThrows(java.io.IOException.class,()->PaperCrownOfflineSave.prepare(directory,request()));
    }
    @Test void resumesAfterFallbackWriteWithoutRecreatingCrown() throws Exception {
        write(primary(),save());var prepared=PaperCrownOfflineSave.prepare(directory,request());
        Files.write(backup(),prepared.removed());
        var retry=PaperCrownOfflineSave.prepare(directory,request());
        assertNotNull(retry.crown());
        PaperCrownOfflineSave.apply(retry,directory.resolve("evidence"));
        assertNull(PaperCrownOfflineSave.prepare(directory,request()).crown());
    }
    private ExclusiveCustodyReservation expected(){return request().source().reservation();}
    /** As the save looks when its player left before the exchange was confirmed. */
    private CompoundBinaryTag unfinished(byte[] original, boolean incoming) {
        var saved=save();var markers=saved.getCompound("BukkitValues");var escrow=markers.getCompound(prefix+"crown_exchange");
        if(original!=null) escrow=escrow.remove(prefix+"consumed").putByteArray(prefix+"original",original);
        markers=markers.put(prefix+"crown_exchange",escrow);
        return saved.put("BukkitValues",incoming ? markers.putString(prefix+"crown_incoming",definition.toString()) : markers);
    }
    @Test void anAbsentPlayersUnconfirmedCrownIsReadFromTheirSave() throws Exception {
        write(primary(),unfinished(new byte[]{1,2},false));
        var first=PaperCrownOfflineSave.placed(directory,expected()).orElseThrow();
        assertEquals(definition,first.definition());assertArrayEquals(new byte[]{1,2},first.original());
        write(primary(),unfinished(null,true));
        assertNull(PaperCrownOfflineSave.placed(directory,expected()).orElseThrow().original());
        assertFalse(PaperCrownOfflineSave.neverPlaced(directory,expected()));
        write(primary(),save());
        assertTrue(PaperCrownOfflineSave.placed(directory,expected()).isEmpty(),"already confirmed");
        var other=new ExclusiveCustodyReservation(UUID.randomUUID(),instance,holder,2,ExclusiveCustodyReservation.State.RESERVED);
        write(primary(),unfinished(new byte[]{1,2},false));
        assertTrue(PaperCrownOfflineSave.placed(directory,other).isEmpty());
        write(primary(),unfinished(new byte[]{1,2},false).put("Inventory",
                ListBinaryTag.from(List.of(save().getCompound("equipment").getCompound("head")))));
        assertTrue(PaperCrownOfflineSave.placed(directory,expected()).isEmpty(),"two Crowns prove nothing");
    }
    @Test void anUnclearSaveNeverProvesACrownWasPlaced() throws Exception {
        for (boolean incoming : new boolean[]{false,true}) {
            byte[] helmet=incoming ? null : new byte[]{1,2};
            var good=unfinished(helmet,incoming);var markers=good.getCompound("BukkitValues");var escrow=markers.getCompound(prefix+"crown_exchange");
            assertFalse(proves(good.put("BukkitValues",markers.putString(prefix+"crown_released","x"))));
            assertFalse(proves(good.put("BukkitValues",markers.putString(prefix+"crown_reclaimed","x"))));
            var both=escrow.putByteArray(prefix+"original",new byte[]{1,2}).putString(prefix+"consumed","x");
            assertFalse(proves(good.put("BukkitValues",markers.put(prefix+"crown_exchange",both))));
            assertFalse(proves(good.put("BukkitValues",markers.put(prefix+"crown_exchange",
                    escrow.remove(prefix+"original").remove(prefix+"consumed")))));
            var equipment=good.getCompound("equipment");var head=equipment.getCompound("head");
            assertFalse(proves(good.put("equipment",equipment.put("head",head.putString("id","minecraft:diamond_helmet")))));
            assertFalse(proves(good.put("equipment",equipment.put("head",head.putInt("count",2)))));
            assertFalse(proves(good.put("equipment",equipment.remove("head"))));
        }
        var delivery=unfinished(null,true);var markers=delivery.getCompound("BukkitValues");
        assertFalse(proves(delivery.put("BukkitValues",markers.putString(prefix+"crown_incoming",UUID.randomUUID().toString()))));
        assertFalse(proves(delivery.put("BukkitValues",markers.remove(prefix+"crown_incoming"))));
        assertFalse(proves(unfinished(new byte[]{1,2},true)));
    }
    private boolean proves(CompoundBinaryTag saved) throws Exception {
        write(primary(),saved);
        return PaperCrownOfflineSave.placed(directory,expected()).isPresent();
    }
    @Test void onlyASaveWithoutAnyTraceCountsAsNeverPlaced() throws Exception {
        var clean=save().remove("equipment").remove("BukkitValues");
        write(primary(),clean);
        assertTrue(PaperCrownOfflineSave.neverPlaced(directory,expected()));
        write(backup(),save());
        assertFalse(PaperCrownOfflineSave.neverPlaced(directory,expected()));
        write(backup(),clean);write(primary(),save().remove("BukkitValues"));
        assertFalse(PaperCrownOfflineSave.neverPlaced(directory,expected()));
        write(primary(),save().remove("equipment"));
        assertFalse(PaperCrownOfflineSave.neverPlaced(directory,expected()));
        Files.delete(primary());
        assertThrows(java.io.IOException.class,()->PaperCrownOfflineSave.neverPlaced(directory,expected()));
    }
    @Test void aCrownConfirmedWhileItsPlayerWasAwayCanBeRemoved() throws Exception {
        byte[] helmet={1,2};
        String digest=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(helmet));
        var receipt=request().source();
        var first=new CrownEquipmentRecovery.Reclamation(operation,new CrownEquipmentRecovery.Receipt(receipt.reservation(),definition,digest),false);
        write(primary(),unfinished(helmet,false));
        PaperCrownOfflineSave.apply(PaperCrownOfflineSave.prepare(directory,first),directory.resolve("evidence"));
        assertEquals(0,PaperCrownSavedPlayer.count(PaperCrownSavedPlayer.read(primary()),instance,definition,0));
        assertNull(PaperCrownOfflineSave.prepare(directory,first).crown());
        write(primary(),unfinished(new byte[]{9},false));
        assertThrows(java.io.IOException.class,()->PaperCrownOfflineSave.prepare(directory,first));
        write(primary(),unfinished(null,true));
        PaperCrownOfflineSave.apply(PaperCrownOfflineSave.prepare(directory,request()),directory.resolve("evidence"));
        assertFalse(PaperCrownSavedPlayer.read(primary()).getCompound("BukkitValues").contains(prefix+"crown_incoming"));
        var wrong=unfinished(null,true);
        write(primary(),wrong.put("BukkitValues",wrong.getCompound("BukkitValues").putString(prefix+"crown_incoming",UUID.randomUUID().toString())));
        assertThrows(java.io.IOException.class,()->PaperCrownOfflineSave.prepare(directory,request()));
    }
    private static byte[] uuidBytes(UUID value){return ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array();}
}
