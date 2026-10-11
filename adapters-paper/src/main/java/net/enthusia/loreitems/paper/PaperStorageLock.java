package net.enthusia.loreitems.paper;

import java.util.Objects;
import org.bukkit.NamespacedKey;
import org.bukkit.block.ShulkerBox;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;


/**
 * Item-level marker that keeps an item out of shulker boxes, bundles and Ender Chests,
 * regardless of global defaults or ordinary per-definition storage overrides. It is ordinary item data, so it is
 * captured with the definition template and survives every template rollout.
 */
public final class PaperStorageLock {
    public static final NamespacedKey KEY = Objects.requireNonNull(
            NamespacedKey.fromString("enthusialoreitems:storage_lock"),
            "Static LoreItems namespaced key must be valid");

    private static final int MAX_DEPTH = 8;
    private static final int MAX_ITEMS = 512;

    private PaperStorageLock() {
    }

    public static boolean isLocked(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return false;
        }
        return item.getPersistentDataContainer().has(KEY);
    }

    static boolean hasLockInTree(ItemStack item) {
        return hasLockInTree(item, 0, new int[] { MAX_ITEMS });
    }

    private static boolean hasLockInTree(ItemStack item, int depth, int[] remaining) {
        if (item == null || item.getType().isAir()) {
            return false;
        }
        if (depth > MAX_DEPTH || remaining[0]-- <= 0 || isLocked(item)) {
            return true;
        }
        String type = item.getType().name();
        if (!(type.endsWith("BUNDLE") || type.endsWith("SHULKER_BOX")) || !item.hasItemMeta()) {
            return false;
        }
        var meta = item.getItemMeta();
        if (meta instanceof BundleMeta bundle) {
            for (ItemStack nested : bundle.getItems()) {
                if (hasLockInTree(nested, depth + 1, remaining)) {
                    return true;
                }
            }
        } else if (meta instanceof BlockStateMeta block && block.getBlockState() instanceof ShulkerBox shulker) {
            for (ItemStack nested : shulker.getInventory().getContents()) {
                if (hasLockInTree(nested, depth + 1, remaining)) {
                    return true;
                }
            }
        }
        return false;
    }
}
