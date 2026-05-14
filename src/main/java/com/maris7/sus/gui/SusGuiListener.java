package com.maris7.sus.gui;

import com.maris7.sus.MarisSusPlugin;
import com.maris7.sus.util.ColorUtil;
import com.maris7.sus.util.PlatformScheduler;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;

public final class SusGuiListener implements Listener {
    private final MarisSusPlugin plugin;
    private final SusGuiManager guiManager;

    public SusGuiListener(MarisSusPlugin plugin, SusGuiManager guiManager) {
        this.plugin = plugin;
        this.guiManager = guiManager;
    }

    @EventHandler(priority = EventPriority.NORMAL)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof SusInventoryHolder)) {
            return;
        }
        if (event.getRawSlot() < 0 || event.getRawSlot() >= event.getView().getTopInventory().getSize()) {
            return;
        }

        event.setCancelled(true);
        ItemStack item = event.getCurrentItem();
        if (item == null || item.getType().isAir()) {
            return;
        }

        int slot = event.getRawSlot();
        if (slot == 45 && item.getType() == Material.ARROW) {
            guiManager.previousPage(player);
            return;
        }

        if (slot == 48 && item.getType() == Material.COMPARATOR) {
            guiManager.toggleSort(player);
            return;
        }

        if (slot == 49 && item.getType() == Material.ANVIL) {
            guiManager.refresh(player, false, true);
            guiManager.play(player, plugin.getConfig().getString("settings.refresh-sound", "BLOCK_ANVIL_USE"));
            return;
        }

        if (slot == 50 && item.getType() == Material.BOOK) {
            guiManager.cycleCheckFilter(player);
            return;
        }

        if (slot == 53 && item.getType() == Material.ARROW) {
            guiManager.nextPage(player);
            return;
        }

        if (slot > 44 || item.getType() != Material.PLAYER_HEAD) {
            return;
        }

        SkullMeta meta = (SkullMeta) item.getItemMeta();
        if (meta == null || meta.getOwningPlayer() == null || meta.getOwningPlayer().getUniqueId() == null) {
            return;
        }

        if (event.getClick() == ClickType.RIGHT || event.isRightClick()) {
            String removedCheck = guiManager.removalCheck(player, meta.getOwningPlayer().getUniqueId());
            int removed = guiManager.clearFlags(player, meta.getOwningPlayer().getUniqueId());
            guiManager.play(player, plugin.getConfig().getString("settings.refresh-sound", "BLOCK_ANVIL_USE"));
            String messageKey = removed > 0 ? "messages.flags-cleared" : "messages.flags-clear-empty";
            player.sendMessage(ColorUtil.colorize(
                    plugin.getConfig().getString(messageKey, "&eĐã xử lý %count% flag của %player%")
                            .replace("%player%", meta.getOwningPlayer().getName() == null ? "Unknown" : meta.getOwningPlayer().getName())
                            .replace("%count%", String.valueOf(removed))
                            .replace("%check%", removedCheck == null ? "Không rõ" : removedCheck)
            ));
            return;
        }

        Player target = Bukkit.getPlayer(meta.getOwningPlayer().getUniqueId());
        if (target == null || !target.isOnline()) {
            player.sendMessage(ColorUtil.colorize(plugin.getConfig().getString("messages.target-offline")));
            guiManager.refresh(player, false, true);
            return;
        }

        player.closeInventory();
        PlatformScheduler.runEntity(plugin, player, () -> {
            player.teleportAsync(target.getLocation());
            guiManager.play(player, plugin.getConfig().getString("settings.teleport-sound", "ENTITY_ENDERMAN_TELEPORT"));
            player.sendMessage(ColorUtil.colorize(plugin.getConfig().getString("messages.teleported").replace("%player%", target.getName())));
        });
    }
}
