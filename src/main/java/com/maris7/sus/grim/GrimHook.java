package com.maris7.sus.grim;

import com.maris7.sus.MarisSusPlugin;
import com.maris7.sus.util.PlatformScheduler;
import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.logging.Level;

public final class GrimHook {
    private final MarisSusPlugin plugin;
    private final ConcurrentMap<UUID, GrimSnapshotRecord> suspects = new ConcurrentHashMap<>();
    private final ConcurrentMap<UUID, GrimSnapshotRecord> liveEventSuspects = new ConcurrentHashMap<>();
    private final AtomicBoolean polling = new AtomicBoolean(false);
    private final Listener bukkitListener = new Listener() {};

    private volatile Plugin grimPlugin;
    private volatile GrimSqliteSyncService sqliteSyncService;
    private volatile boolean hookReady;
    private PlatformScheduler.Cancellable pollTask;

    public GrimHook(MarisSusPlugin plugin) {
        this.plugin = plugin;
    }

    public synchronized void start() {
        shutdown();

        this.grimPlugin = Bukkit.getPluginManager().getPlugin("GrimAC");
        if (grimPlugin == null || !grimPlugin.isEnabled()) {
            this.hookReady = false;
            return;
        }

        File sqliteFile = new File(grimPlugin.getDataFolder(), "violations.sqlite");
        this.sqliteSyncService = new GrimSqliteSyncService(plugin, sqliteFile);
        this.hookReady = true;

        subscribeToFlagEvent();
        registerBukkitFlagEventListener();
        schedulePolling();
        requestImmediateRefresh();
    }

    public synchronized void shutdown() {
        if (pollTask != null) {
            pollTask.cancel();
            pollTask = null;
        }
        HandlerList.unregisterAll(bukkitListener);
        this.sqliteSyncService = null;
        this.grimPlugin = null;
        this.hookReady = false;
        suspects.clear();
        liveEventSuspects.clear();
        polling.set(false);
    }

    public boolean isHookReady() {
        return hookReady;
    }

    public List<GrimSnapshotRecord> snapshotRecords() {
        cleanupLiveEventRecords();
        return mergedSnapshot();
    }

    public List<GrimSnapshotRecord> fetchLatestRecords() {
        List<GrimSnapshotRecord> records = readSnapshotSafely();
        suspects.clear();
        for (GrimSnapshotRecord record : records) {
            suspects.put(record.uniqueId(), record);
        }
        cleanupLiveEventRecords();
        return mergedSnapshot();
    }

    public int clearFlags(UUID uniqueId, String checkName) {
        int removed = 0;
        GrimSnapshotRecord existing = suspects.get(uniqueId);
        if (existing != null) {
            removed += countRemoved(existing, checkName);
            GrimSnapshotRecord updated = removeFromRecord(existing, checkName);
            if (updated == null) {
                suspects.remove(uniqueId);
            } else {
                suspects.put(uniqueId, updated);
            }
        }

        GrimSnapshotRecord live = liveEventSuspects.get(uniqueId);
        if (live != null) {
            removed += countRemoved(live, checkName);
            GrimSnapshotRecord updatedLive = removeFromRecord(live, checkName);
            if (updatedLive == null) {
                liveEventSuspects.remove(uniqueId);
            } else {
                liveEventSuspects.put(uniqueId, updatedLive);
            }
        }

        GrimSqliteSyncService service = this.sqliteSyncService;
        if (service != null) {
            try {
                removed += service.deleteViolations(uniqueId, checkName);
                requestImmediateRefresh();
            } catch (Exception exception) {
                plugin.getLogger().log(Level.WARNING, "Không xóa được flag Grim trong SQLite.", exception);
            }
        }

        return removed;
    }

    public void requestImmediateRefresh() {
        if (!hookReady || sqliteSyncService == null || polling.getAndSet(true)) {
            return;
        }

        CompletableFuture
                .supplyAsync(this::readSnapshotSafely, plugin.getWorkerPool())
                .whenComplete((records, throwable) -> {
                    try {
                        if (throwable != null) {
                            plugin.getLogger().log(Level.WARNING, "Đồng bộ Grim SQLite thất bại.", throwable);
                            return;
                        }
                        if (records == null) {
                            return;
                        }
                        suspects.clear();
                        for (GrimSnapshotRecord record : records) {
                            suspects.put(record.uniqueId(), record);
                        }
                        cleanupLiveEventRecords();
                    } finally {
                        polling.set(false);
                    }
                });
    }

    private List<GrimSnapshotRecord> mergedSnapshot() {
        ConcurrentMap<UUID, GrimSnapshotRecord> merged = new ConcurrentHashMap<>(suspects);
        for (GrimSnapshotRecord liveRecord : liveEventSuspects.values()) {
            merged.merge(liveRecord.uniqueId(), liveRecord, this::mergeRecords);
        }

        List<GrimSnapshotRecord> snapshot = new ArrayList<>(merged.values());
        snapshot.sort(Comparator.comparingLong(GrimSnapshotRecord::lastFlagAt).reversed());
        return snapshot;
    }

    private GrimSnapshotRecord mergeRecords(GrimSnapshotRecord first, GrimSnapshotRecord second) {
        Set<String> checks = new LinkedHashSet<>();
        if (first.checks() != null) {
            checks.addAll(first.checks());
        }
        if (second.checks() != null) {
            checks.addAll(second.checks());
        }

        GrimSnapshotRecord latest = first.lastFlagAt() >= second.lastFlagAt() ? first : second;
        return new GrimSnapshotRecord(
                first.uniqueId(),
                latest.lastCheck(),
                Set.copyOf(checks),
                Math.max(first.totalFlags(), second.totalFlags()),
                Math.max(first.lastFlagAt(), second.lastFlagAt())
        );
    }

    private int countRemoved(GrimSnapshotRecord record, String checkName) {
        if (record == null) {
            return 0;
        }
        if (checkName == null || checkName.isBlank()) {
            return Math.max(1, record.totalFlags());
        }
        for (String check : record.checks()) {
            if (check.equalsIgnoreCase(checkName)) {
                return 1;
            }
        }
        return 0;
    }

    private GrimSnapshotRecord removeFromRecord(GrimSnapshotRecord record, String checkName) {
        if (record == null) {
            return null;
        }
        if (checkName == null || checkName.isBlank()) {
            return null;
        }

        Set<String> checks = new LinkedHashSet<>();
        for (String check : record.checks()) {
            if (!check.equalsIgnoreCase(checkName)) {
                checks.add(check);
            }
        }
        if (checks.isEmpty()) {
            return null;
        }

        String lastCheck = record.lastCheck();
        if (lastCheck != null && lastCheck.equalsIgnoreCase(checkName)) {
            lastCheck = checks.iterator().next();
        }

        return new GrimSnapshotRecord(
                record.uniqueId(),
                lastCheck,
                Set.copyOf(checks),
                Math.max(1, record.totalFlags() - 1),
                record.lastFlagAt()
        );
    }

    private void cleanupLiveEventRecords() {
        long ttlMillis = Math.max(15_000L, plugin.getConfig().getLong("settings.grim-live-ttl-millis", 120_000L));
        long now = System.currentTimeMillis();
        liveEventSuspects.entrySet().removeIf(entry -> now - entry.getValue().lastFlagAt() > ttlMillis);
    }

    private void recordLiveFlag(UUID uniqueId, String checkName, long flaggedAt) {
        if (uniqueId == null) {
            return;
        }

        String resolvedCheck = (checkName == null || checkName.isBlank()) ? "Unknown" : checkName.trim();
        long safeTimestamp = Math.max(1L, flaggedAt);

        liveEventSuspects.compute(uniqueId, (ignored, existing) -> {
            if (existing == null) {
                return new GrimSnapshotRecord(
                        uniqueId,
                        resolvedCheck,
                        Set.of(resolvedCheck),
                        1,
                        safeTimestamp
                );
            }

            Set<String> checks = new LinkedHashSet<>(existing.checks());
            checks.add(resolvedCheck);

            return new GrimSnapshotRecord(
                    uniqueId,
                    safeTimestamp >= existing.lastFlagAt() ? resolvedCheck : existing.lastCheck(),
                    Set.copyOf(checks),
                    existing.totalFlags() + 1,
                    Math.max(existing.lastFlagAt(), safeTimestamp)
            );
        });
    }

    private List<GrimSnapshotRecord> readSnapshotSafely() {
        GrimSqliteSyncService service = this.sqliteSyncService;
        if (service == null || !service.exists()) {
            return Collections.emptyList();
        }
        try {
            return service.loadSuspects();
        } catch (Exception exception) {
            plugin.getLogger().log(Level.WARNING, "Không đọc được dữ liệu Grim từ SQLite.", exception);
            return Collections.emptyList();
        }
    }

    private void schedulePolling() {
        long periodTicks = Math.max(20L, plugin.getConfig().getLong("settings.sqlite-poll-ticks", 40L));
        this.pollTask = PlatformScheduler.runAsyncTimer(plugin, () -> {
            GrimSqliteSyncService service = sqliteSyncService;
            if (service == null || !service.exists()) {
                return;
            }
            if (service.hasDatabaseChanged()) {
                requestImmediateRefresh();
            }
        }, periodTicks, periodTicks);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private void subscribeToFlagEvent() {
        try {
            Class<?> grimAbstractApiClass = Class.forName("ac.grim.grimac.api.GrimAbstractAPI");
            RegisteredServiceProvider<?> provider = Bukkit.getServicesManager().getRegistration((Class) grimAbstractApiClass);
            if (provider == null) {
                return;
            }

            Object api = provider.getProvider();
            Method getEventBus = grimAbstractApiClass.getMethod("getEventBus");
            Object eventBus = getEventBus.invoke(api);
            if (eventBus == null) {
                return;
            }

            Object grimPluginAdapter = createGrimPluginAdapter();
            if (grimPluginAdapter == null) {
                return;
            }

            Class<?> grimPluginClass = Class.forName("ac.grim.grimac.api.plugin.GrimPlugin");
            Method subscribeMethod = eventBus.getClass().getMethod("subscribe", grimPluginClass, Class.class, Consumer.class);

            for (String className : List.of(
                    "ac.grim.grimac.api.events.FlagEvent",
                    "ac.grim.grimac.api.event.events.FlagEvent"
            )) {
                try {
                    Class<?> flagEventClass = Class.forName(className);
                    subscribeMethod.invoke(eventBus, grimPluginAdapter, flagEventClass, (Consumer<Object>) this::handleFlagEvent);
                    return;
                } catch (ClassNotFoundException ignored) {
                }
            }
        } catch (NoSuchMethodException ignored) {
        } catch (Throwable throwable) {
            plugin.getLogger().log(Level.FINE, "Không đăng ký được FlagEvent với GrimAPI. Sẽ dùng Bukkit event/SQLite polling.", throwable);
        }
    }

    @SuppressWarnings("unchecked")
    private void registerBukkitFlagEventListener() {
        for (String className : List.of(
                "ac.grim.grimac.api.events.FlagEvent",
                "ac.grim.grimac.api.event.events.FlagEvent"
        )) {
            try {
                Class<?> eventClass = Class.forName(className);
                if (!Event.class.isAssignableFrom(eventClass)) {
                    continue;
                }

                EventExecutor executor = (ignored, event) -> handleFlagEvent(event);
                Bukkit.getPluginManager().registerEvent(
                        (Class<? extends Event>) eventClass,
                        bukkitListener,
                        EventPriority.MONITOR,
                        executor,
                        plugin,
                        true
                );
                return;
            } catch (Throwable ignored) {
            }
        }
    }

    private void handleFlagEvent(Object event) {
        plugin.getWorkerPool().execute(() -> {
            try {
                UUID uniqueId = extractUuid(event);
                String checkName = extractCheckName(event);
                recordLiveFlag(uniqueId, checkName, System.currentTimeMillis());
                requestImmediateRefresh();
            } catch (Throwable throwable) {
                plugin.getLogger().log(Level.FINE, "Không đọc được dữ liệu từ Grim FlagEvent.", throwable);
                requestImmediateRefresh();
            }
        });
    }

    private UUID extractUuid(Object event) {
        for (String accessor : List.of("getUser", "user", "getPlayer", "player", "getGrimUser", "getProfile", "profile")) {
            Object playerLike = invokeFirst(event, accessor);
            UUID resolved = resolveUuidFromPlayerLike(playerLike);
            if (resolved != null) {
                return resolved;
            }
        }
        return toUuid(invokeFirst(event, "getUniqueId", "uniqueId", "getUuid", "uuid", "getPlayerUUID", "playerUUID"));
    }

    private UUID resolveUuidFromPlayerLike(Object playerLike) {
        if (playerLike == null) {
            return null;
        }
        UUID direct = toUuid(invokeFirst(playerLike, "getUniqueId", "uniqueId", "getUuid", "uuid"));
        if (direct != null) {
            return direct;
        }
        Object nested = invokeFirst(playerLike, "getBukkitPlayer", "bukkitPlayer", "getPlayer", "player");
        return toUuid(invokeFirst(nested, "getUniqueId", "uniqueId", "getUuid", "uuid"));
    }

    private String extractCheckName(Object event) {
        Object directName = invokeFirst(event, "getCheckName", "checkName", "getName", "name");
        if (directName != null && !String.valueOf(directName).isBlank()) {
            return String.valueOf(directName).trim();
        }
        Object check = invokeFirst(event, "getCheck", "check", "getCheckData");
        if (check instanceof String text) {
            return text;
        }
        if (check != null) {
            Object name = invokeFirst(check, "getCheckName", "checkName", "getAlternativeName", "getDisplayName", "getName", "name");
            if (name != null) {
                return String.valueOf(name);
            }
        }
        Object verbose = invokeFirst(event, "getVerbose", "verbose");
        if (verbose != null) {
            String text = String.valueOf(verbose);
            if (!text.isBlank()) {
                return text.split(" ")[0];
            }
        }
        return "Unknown";
    }

    private Object invokeFirst(Object instance, String... methodNames) {
        if (instance == null) {
            return null;
        }
        for (String methodName : methodNames) {
            try {
                Method method = instance.getClass().getMethod(methodName);
                return method.invoke(instance);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private UUID toUuid(Object value) {
        if (value instanceof UUID uuid) {
            return uuid;
        }
        if (value instanceof String text) {
            String normalized = text.trim();
            try {
                return UUID.fromString(normalized);
            } catch (IllegalArgumentException ignored) {
                if (normalized.length() == 32) {
                    normalized = normalized.replaceFirst(
                            "([0-9a-fA-F]{8})([0-9a-fA-F]{4})([0-9a-fA-F]{4})([0-9a-fA-F]{4})([0-9a-fA-F]{12})",
                            "$1-$2-$3-$4-$5"
                    );
                    try {
                        return UUID.fromString(normalized);
                    } catch (IllegalArgumentException ignoredAgain) {
                        return null;
                    }
                }
                return null;
            }
        }
        return null;
    }

    private Object createGrimPluginAdapter() {
        try {
            Class<?> grimPluginClass = Class.forName("ac.grim.grimac.api.plugin.GrimPlugin");
            Class<?> basicGrimPluginClass = Class.forName("ac.grim.grimac.api.plugin.impl.BasicGrimPlugin");
            Constructor<?> constructor = basicGrimPluginClass.getConstructor(
                    java.util.logging.Logger.class,
                    File.class,
                    String.class,
                    String.class,
                    List.class
            );
            Object instance = constructor.newInstance(
                    plugin.getLogger(),
                    plugin.getDataFolder(),
                    plugin.getDescription().getVersion(),
                    plugin.getDescription().getDescription(),
                    plugin.getDescription().getAuthors()
            );
            if (grimPluginClass.isInstance(instance)) {
                return instance;
            }
        } catch (Throwable throwable) {
            plugin.getLogger().log(Level.FINE, "Không tạo được BasicGrimPlugin adapter.", throwable);
        }
        return null;
    }
}
