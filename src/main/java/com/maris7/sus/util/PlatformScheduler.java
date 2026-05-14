package com.maris7.sus.util;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.concurrent.TimeUnit;

public final class PlatformScheduler {
    private static final boolean FOLIA = detectFolia();

    private PlatformScheduler() {
    }

    public static boolean isFolia() {
        return FOLIA;
    }

    public static void runEntity(Plugin plugin, Entity entity, Runnable task) {
        if (entity == null || task == null) {
            return;
        }
        if (FOLIA) {
            entity.getScheduler().run(plugin, scheduledTask -> task.run(), null);
            return;
        }
        Bukkit.getScheduler().runTask(plugin, task);
    }

    public static void runAtLocation(Plugin plugin, Location location, Runnable task) {
        if (location == null || location.getWorld() == null || task == null) {
            return;
        }
        if (FOLIA) {
            Bukkit.getRegionScheduler().execute(plugin, location, task);
            return;
        }
        Bukkit.getScheduler().runTask(plugin, task);
    }

    public static void runAsync(Plugin plugin, Runnable task) {
        if (task == null) {
            return;
        }
        if (FOLIA) {
            Bukkit.getAsyncScheduler().runNow(plugin, scheduledTask -> task.run());
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, task);
    }

    public static Cancellable runAsyncTimer(Plugin plugin, Runnable task, long delayTicks, long periodTicks) {
        if (FOLIA) {
            io.papermc.paper.threadedregions.scheduler.ScheduledTask scheduledTask =
                    Bukkit.getAsyncScheduler().runAtFixedRate(
                            plugin,
                            ignored -> task.run(),
                            ticksToMillis(delayTicks),
                            ticksToMillis(periodTicks),
                            TimeUnit.MILLISECONDS
                    );
            return scheduledTask::cancel;
        }
        BukkitTask bukkitTask = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, task, delayTicks, periodTicks);
        return bukkitTask::cancel;
    }

    private static long ticksToMillis(long ticks) {
        return Math.max(1L, ticks) * 50L;
    }

    private static boolean detectFolia() {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }

    @FunctionalInterface
    public interface Cancellable {
        void cancel();
    }
}
