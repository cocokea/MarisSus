package com.maris7.sus.util;

import com.maris7.sus.model.SuspectEntry;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.ArrayList;
import java.util.List;

public final class ItemFactory {
    private static final String CHECKS_LINE_PREFIX = "&8• &f        &#FFD600";
    private static final String CHECKS_SEPARATOR = "&7, &#FFD600";
    private static final int CHECKS_PER_LINE = 3;

    private ItemFactory() {
    }

    public static ItemStack navigation(Material material, String name, List<String> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return item;
        }
        meta.setDisplayName(ColorUtil.colorize(name));
        meta.setLore(ColorUtil.colorize(lore));
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        item.setItemMeta(meta);
        return item;
    }

    public static ItemStack suspectHead(SuspectEntry entry, String displayName, List<String> loreTemplate) {
        ItemStack item = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta meta = (SkullMeta) item.getItemMeta();
        if (meta == null) {
            return item;
        }

        OfflinePlayer offlinePlayer = Bukkit.getOfflinePlayer(entry.uniqueId());
        meta.setOwningPlayer(offlinePlayer);
        meta.setDisplayName(ColorUtil.colorize(displayName.replace("%player%", entry.playerName())));

        String formattedTime = TimeUtil.formatVietnamTime(entry.lastFlagAt());
        List<String> lore = new ArrayList<>();
        List<String> checks = entry.checks() == null ? List.of() : entry.checks();
        List<String> wrappedCheckLines = wrapChecks(checks);

        for (String line : loreTemplate) {
            if (line.contains("%check%")) {
                appendChecksLore(lore, line, wrappedCheckLines, entry);
                continue;
            }

            lore.add(applyCommonPlaceholders(line, entry, formattedTime));
        }
        meta.setLore(ColorUtil.colorize(lore));
        item.setItemMeta(meta);
        return item;
    }

    private static void appendChecksLore(List<String> lore, String line, List<String> wrappedCheckLines, SuspectEntry entry) {
        String formattedTime = TimeUtil.formatVietnamTime(entry.lastFlagAt());
        if (wrappedCheckLines.isEmpty()) {
            lore.add(applyCommonPlaceholders(line.replace("%check%", "Không có"), entry, formattedTime));
            return;
        }

        lore.add(applyCommonPlaceholders(line.replace("%check%", wrappedCheckLines.get(0)), entry, formattedTime));
        for (int i = 1; i < wrappedCheckLines.size(); i++) {
            lore.add(CHECKS_LINE_PREFIX + wrappedCheckLines.get(i));
        }
    }

    private static String applyCommonPlaceholders(String line, SuspectEntry entry, String formattedTime) {
        return line
                .replace("%player%", entry.playerName())
                .replace("%source%", entry.source())
                .replace("%flags%", String.valueOf(entry.totalFlags()))
                .replace("%last_flag%", formattedTime)
                .replace("%left_click%", "Chuột trái để dịch chuyển")
                .replace("%right_click%", "Chuột phải để xóa flag");
    }

    private static List<String> wrapChecks(List<String> checks) {
        if (checks == null || checks.isEmpty()) {
            return List.of();
        }

        List<String> wrapped = new ArrayList<>();
        for (int i = 0; i < checks.size(); i += CHECKS_PER_LINE) {
            int end = Math.min(i + CHECKS_PER_LINE, checks.size());
            wrapped.add(joinChecks(checks.subList(i, end)));
        }
        return wrapped;
    }

    private static String joinChecks(List<String> checks) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < checks.size(); i++) {
            if (i > 0) {
                builder.append(CHECKS_SEPARATOR);
            }
            builder.append(checks.get(i));
        }
        return builder.toString();
    }
}