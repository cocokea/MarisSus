package com.maris7.sus.totemguard;

import com.maris7.sus.MarisSusPlugin;
import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.logging.Level;

public final class TotemGuardHook {
    private final MarisSusPlugin plugin;
    private final ConcurrentMap<UUID, TotemGuardSnapshotRecord> suspects = new ConcurrentHashMap<>();
    private final Listener listener = new Listener() {};

    private volatile boolean hookReady;

    public TotemGuardHook(MarisSusPlugin plugin) {
        this.plugin = plugin;
    }

    public synchronized void start() {
        shutdown();

        Plugin totemGuard = Bukkit.getPluginManager().getPlugin("TotemGuard");
        if (totemGuard == null || !totemGuard.isEnabled()) {
            this.hookReady = false;
            return;
        }

        boolean providerReady = tryInitProvider();
        boolean eventReady = registerFlagEventListener();
        this.hookReady = providerReady || eventReady;
    }

    public synchronized void shutdown() {
        HandlerList.unregisterAll(listener);
        suspects.clear();
        hookReady = false;
    }

    public boolean isHookReady() {
        return hookReady;
    }

    public List<TotemGuardSnapshotRecord> snapshotRecords() {
        cleanupExpired();
        List<TotemGuardSnapshotRecord> snapshot = new ArrayList<>(suspects.values());
        snapshot.sort(Comparator.comparingLong(TotemGuardSnapshotRecord::lastFlagAt).reversed());
        return snapshot;
    }

    public void forceRefresh() {
        cleanupExpired();
    }

    public int clearFlags(UUID uniqueId, String checkName) {
        TotemGuardSnapshotRecord existing = suspects.get(uniqueId);
        if (existing == null) {
            return 0;
        }
        if (checkName == null || checkName.isBlank()) {
            suspects.remove(uniqueId);
            return Math.max(1, existing.totalFlags());
        }

        boolean hadCheck = existing.checks().stream().anyMatch(check -> check.equalsIgnoreCase(checkName));
        if (!hadCheck) {
            return 0;
        }

        Set<String> remaining = new LinkedHashSet<>();
        for (String check : existing.checks()) {
            if (!check.equalsIgnoreCase(checkName)) {
                remaining.add(check);
            }
        }

        if (remaining.isEmpty()) {
            suspects.remove(uniqueId);
            return 1;
        }

        String lastCheck = existing.lastCheck();
        if (lastCheck != null && lastCheck.equalsIgnoreCase(checkName)) {
            lastCheck = remaining.iterator().next();
        }

        suspects.put(uniqueId, new TotemGuardSnapshotRecord(
                existing.uniqueId(),
                existing.playerName(),
                lastCheck,
                Set.copyOf(remaining),
                Math.max(1, existing.totalFlags() - 1),
                existing.lastFlagAt()
        ));
        return 1;
    }

    private boolean tryInitProvider() {
        try {
            Class<?> providerClass = Class.forName("com.deathmotion.totemguard.api.TotemGuardProvider");
            Method getApi = providerClass.getMethod("getAPI");
            return getApi.invoke(null) != null;
        } catch (Throwable throwable) {
            plugin.getLogger().log(Level.FINE, "Không lấy được TotemGuardProvider, sẽ vẫn thử hook bằng Bukkit event.", throwable);
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private boolean registerFlagEventListener() {
        try {
            Class<?> eventClass = Class.forName("com.deathmotion.totemguard.api.events.FlagEvent");
            if (!Event.class.isAssignableFrom(eventClass)) {
                return false;
            }

            EventExecutor executor = (ignored, event) -> handleFlagEvent(event);
            Bukkit.getPluginManager().registerEvent(
                    (Class<? extends Event>) eventClass,
                    listener,
                    EventPriority.MONITOR,
                    executor,
                    plugin,
                    true
            );
            return true;
        } catch (Throwable throwable) {
            plugin.getLogger().log(Level.WARNING, "Không đăng ký được hook TotemGuard FlagEvent.", throwable);
            return false;
        }
    }

    private void handleFlagEvent(Event event) {
        plugin.getWorkerPool().execute(() -> {
            try {
                Method getTotemUser = event.getClass().getMethod("getTotemUser");
                Method getCheck = event.getClass().getMethod("getCheck");
                Object totemUser = getTotemUser.invoke(event);
                Object check = getCheck.invoke(event);
                if (totemUser == null || check == null) {
                    return;
                }

                Method getUniqueId = totemUser.getClass().getMethod("getUniqueId");
                Method getName = totemUser.getClass().getMethod("getName");
                Method getCheckName = check.getClass().getMethod("getCheckName");

                UUID uniqueId = (UUID) getUniqueId.invoke(totemUser);
                String playerName = String.valueOf(getName.invoke(totemUser));
                String checkName = String.valueOf(getCheckName.invoke(check));
                long now = System.currentTimeMillis();

                suspects.compute(uniqueId, (uuid, old) -> {
                    Set<String> checks = new LinkedHashSet<>();
                    int totalFlags = 1;
                    long lastFlagAt = now;
                    String resolvedName = playerName;
                    if (old != null) {
                        checks.addAll(old.checks());
                        totalFlags = old.totalFlags() + 1;
                        lastFlagAt = Math.max(old.lastFlagAt(), now);
                        if (resolvedName == null || resolvedName.isBlank()) {
                            resolvedName = old.playerName();
                        }
                    }
                    checks.add(checkName);
                    return new TotemGuardSnapshotRecord(uuid, resolvedName, checkName, Set.copyOf(checks), totalFlags, lastFlagAt);
                });
            } catch (Throwable throwable) {
                plugin.getLogger().log(Level.FINE, "Không xử lý được TotemGuard FlagEvent.", throwable);
            }
        });
    }

    private void cleanupExpired() {
        long ttlMillis = Math.max(15L, plugin.getConfig().getLong("settings.totemguard-ttl-seconds", 300L)) * 1000L;
        long threshold = System.currentTimeMillis() - ttlMillis;
        suspects.entrySet().removeIf(entry -> entry.getValue().lastFlagAt() < threshold);
    }
}
