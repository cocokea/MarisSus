package com.maris7.sus.command;

import com.maris7.sus.MarisSusPlugin;
import com.maris7.sus.gui.SusGuiManager;
import com.maris7.sus.util.ColorUtil;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

public final class SusCommand implements CommandExecutor {
    private final MarisSusPlugin plugin;
    private final SusGuiManager guiManager;

    public SusCommand(MarisSusPlugin plugin, SusGuiManager guiManager) {
        this.plugin = plugin;
        this.guiManager = guiManager;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("marissus.reload")) {
                sender.sendMessage(ColorUtil.colorize(plugin.getConfig().getString("messages.no-permission")));
                return true;
            }
            plugin.reloadMarisSus();
            sender.sendMessage(ColorUtil.colorize(plugin.getConfig().getString("messages.reloaded")));
            return true;
        }

        if (!(sender instanceof Player player)) {
            sender.sendMessage(ColorUtil.colorize(plugin.getConfig().getString("messages.player-only")));
            return true;
        }

        if (!player.hasPermission("marissus.use")) {
            player.sendMessage(ColorUtil.colorize(plugin.getConfig().getString("messages.no-permission")));
            return true;
        }

        if (!plugin.getGrimHook().isHookReady() && !plugin.getTotemGuardHook().isHookReady()) {
            player.sendMessage(ColorUtil.colorize(plugin.getConfig().getString("messages.no-hooks-ready")));
            return true;
        }

        if (args.length > 0 && args[0].equalsIgnoreCase("search")) {
            if (args.length < 2) {
                player.sendMessage(ColorUtil.colorize(plugin.getConfig().getString("messages.search-usage")));
                return true;
            }
            guiManager.openSearch(player, args[1]);
            return true;
        }

        guiManager.open(player);
        return true;
    }
}
