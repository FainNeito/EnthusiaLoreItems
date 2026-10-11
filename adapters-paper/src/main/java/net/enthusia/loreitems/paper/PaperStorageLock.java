package net.enthusia.loreitems.paper;

import java.util.Objects;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;


/**
 * Item-level marker that keeps an item out of shulker boxes, bundles and Ender Chests,
 * regardless of global defaults or ordinary per-definition storage overrides. It is ordinary item data, so it is
 * captured with the definition template and survives every template rollout.
 */
public final class PaperStorageLock {
    public static final NamespacedKey KEY = Objects.requireNonNull(
            NamespacedKey.fromString("enthusialoreitems:storage_lock"),
            "Static LoreItems namespaced key must be valid");

    private PaperStorageLock() {
    }

    public static boolean isLocked(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return false;
        }
        return item.getPersistentDataContainer().has(KEY);
    }
}
