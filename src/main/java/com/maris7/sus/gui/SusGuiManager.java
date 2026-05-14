package com.maris7.sus.gui;

import com.maris7.sus.MarisSusPlugin;
import com.maris7.sus.grim.GrimHook;
import com.maris7.sus.grim.GrimSnapshotRecord;
import com.maris7.sus.model.SuspectEntry;
import com.maris7.sus.totemguard.TotemGuardHook;
import com.maris7.sus.totemguard.TotemGuardSnapshotRecord;
import com.maris7.sus.util.ColorUtil;
import com.maris7.sus.util.ItemFactory;
import com.maris7.sus.util.PlatformScheduler;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

public final class SusGuiManager {
    public static final int PAGE_SIZE = 45;

    private final MarisSusPlugin plugin;
    private final GrimHook grimHook;
    private final TotemGuardHook totemGuardHook;
    private final ConcurrentMap<UUID, ViewerState> viewerStates = new ConcurrentHashMap<>();

    public SusGuiManager(MarisSusPlugin plugin, GrimHook grimHook, TotemGuardHook totemGuardHook) {
        this.plugin = plugin;
        this.grimHook = grimHook;
        this.totemGuardHook = totemGuardHook;
    }

    public void open(Player viewer) {
        ViewerState state = state(viewer.getUniqueId());
        state.page = 0;
        state.searchPlayer = null;
        refresh(viewer, false, true);
    }

    public void openSearch(Player viewer, String playerName) {
        ViewerState state = state(viewer.getUniqueId());
        state.page = 0;
        state.searchPlayer = playerName;
        refresh(viewer, false, true);
    }

    public void nextPage(Player viewer) {
        ViewerState state = state(viewer.getUniqueId());
        state.page = Math.max(0, state.page + 1);
        refresh(viewer, true, false);
    }

    public void previousPage(Player viewer) {
        ViewerState state = state(viewer.getUniqueId());
        state.page = Math.max(0, state.page - 1);
        refresh(viewer, true, false);
    }

    public void toggleSort(Player viewer) {
        ViewerState state = state(viewer.getUniqueId());
        state.page = 0;
        state.sortMode = state.sortMode.next();
        refresh(viewer, true, false);
    }

    public String activeCheck(Player viewer) {
        return state(viewer.getUniqueId()).selectedCheck;
    }

    public String removalCheck(Player viewer, UUID suspectId) {
        ViewerState state = state(viewer.getUniqueId());
        if (state.selectedCheck != null && !state.selectedCheck.isBlank()) {
            return state.selectedCheck;
        }
        SuspectEntry visible = state.visibleEntries.get(suspectId);
        if (visible != null && visible.lastCheck() != null && !visible.lastCheck().isBlank()) {
            return visible.lastCheck();
        }
        return null;
    }

    public int clearFlags(Player viewer, UUID uniqueId) {
        String resolvedCheck = removalCheck(viewer, uniqueId);
        int removed = grimHook.clearFlags(uniqueId, resolvedCheck);
        removed += totemGuardHook.clearFlags(uniqueId, resolvedCheck);
        refresh(viewer, false, true);
        return removed;
    }

    public void cycleCheckFilter(Player viewer) {
        ViewerState state = state(viewer.getUniqueId());
        List<String> checks = new ArrayList<>(state.availableChecks);
        if (checks.isEmpty()) {
            state.selectedCheck = null;
            state.page = 0;
            refresh(viewer, true, false);
            return;
        }

        int currentIndex = -1;
        for (int i = 0; i < checks.size(); i++) {
            if (checks.get(i).equalsIgnoreCase(state.selectedCheck)) {
                currentIndex = i;
                break;
            }
        }

        if (currentIndex == -1) {
            state.selectedCheck = checks.get(0);
        } else if (currentIndex + 1 >= checks.size()) {
            state.selectedCheck = null;
        } else {
            state.selectedCheck = checks.get(currentIndex + 1);
        }

        state.page = 0;
        refresh(viewer, true, false);
    }

    public void refresh(Player viewer, boolean clickSound, boolean forceRefresh) {
        ViewerState currentState = state(viewer.getUniqueId());
        long requestId = currentState.nextRefreshId();
        ViewerStateSnapshot stateSnapshot = currentState.snapshot(requestId);
        Map<UUID, String> onlinePlayers = Bukkit.getOnlinePlayers().stream()
                .collect(Collectors.toMap(Player::getUniqueId, Player::getName));

        CompletableFuture
                .supplyAsync(() -> buildSnapshot(forceRefresh, stateSnapshot, onlinePlayers), plugin.getWorkerPool())
                .thenAccept(snapshot -> PlatformScheduler.runEntity(plugin, viewer, () -> applyInventory(viewer, snapshot, clickSound)));
    }

    private GuiSnapshot buildSnapshot(boolean forceRefresh, ViewerStateSnapshot stateSnapshot, Map<UUID, String> onlinePlayers) {
        Map<UUID, AggregateSuspect> aggregateMap = new HashMap<>();

        List<GrimSnapshotRecord> grimRecords = forceRefresh ? grimHook.fetchLatestRecords() : grimHook.snapshotRecords();
        for (GrimSnapshotRecord record : grimRecords) {
            String playerName = onlinePlayers.get(record.uniqueId());
            if (playerName == null) {
                continue;
            }
            aggregateMap.computeIfAbsent(record.uniqueId(), ignored -> new AggregateSuspect(record.uniqueId(), playerName))
                    .mergeGrim(record, playerName);
        }

        if (forceRefresh) {
            totemGuardHook.forceRefresh();
        }
        for (TotemGuardSnapshotRecord record : totemGuardHook.snapshotRecords()) {
            String playerName = onlinePlayers.get(record.uniqueId());
            if (playerName == null) {
                continue;
            }
            aggregateMap.computeIfAbsent(record.uniqueId(), ignored -> new AggregateSuspect(record.uniqueId(), playerName))
                    .mergeTotem(record, playerName);
        }

        List<String> availableChecks = aggregateMap.values().stream()
                .map(AggregateSuspect::checks)
                .flatMap(Collection::stream)
                .filter(check -> check != null && !check.isBlank())
                .distinct()
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();

        String activeCheck = normalizeSelectedCheck(stateSnapshot.selectedCheck(), availableChecks);

        List<SuspectEntry> suspects = aggregateMap.values().stream()
                .map(AggregateSuspect::toEntry)
                .filter(entry -> stateSnapshot.searchPlayer() == null || entry.playerName().equalsIgnoreCase(stateSnapshot.searchPlayer()))
                .filter(entry -> activeCheck == null || containsIgnoreCase(entry.checks(), activeCheck))
                .sorted(createComparator(stateSnapshot.sortMode()))
                .toList();

        return new GuiSnapshot(
                suspects,
                availableChecks,
                activeCheck,
                stateSnapshot.page(),
                stateSnapshot.sortMode(),
                stateSnapshot.searchPlayer(),
                stateSnapshot.requestId()
        );
    }

    private Comparator<SuspectEntry> createComparator(SortMode sortMode) {
        return switch (sortMode) {
            case DEFAULT -> Comparator.comparingInt(SuspectEntry::totalFlags).reversed()
                    .thenComparing(Comparator.comparingLong(SuspectEntry::lastFlagAt).reversed())
                    .thenComparing(SuspectEntry::playerName, String.CASE_INSENSITIVE_ORDER);
            case NEWEST -> Comparator.comparingLong(SuspectEntry::lastFlagAt).reversed()
                    .thenComparing(Comparator.comparingInt(SuspectEntry::totalFlags).reversed())
                    .thenComparing(SuspectEntry::playerName, String.CASE_INSENSITIVE_ORDER);
            case OLDEST -> Comparator.comparingLong(SuspectEntry::lastFlagAt)
                    .thenComparing(Comparator.comparingInt(SuspectEntry::totalFlags).reversed())
                    .thenComparing(SuspectEntry::playerName, String.CASE_INSENSITIVE_ORDER);
        };
    }

    private void applyInventory(Player viewer, GuiSnapshot snapshot, boolean clickSound) {
        if (!viewer.isOnline()) {
            return;
        }

        ViewerState state = state(viewer.getUniqueId());
        if (snapshot.requestId() != state.currentRefreshId()) {
            return;
        }

        state.availableChecks = snapshot.availableChecks();
        state.selectedCheck = snapshot.activeCheck();
        state.sortMode = snapshot.sortMode();
        state.searchPlayer = snapshot.searchPlayer();
        state.visibleEntries = snapshot.suspects().stream()
                .collect(Collectors.toMap(SuspectEntry::uniqueId, entry -> entry, (left, right) -> left, LinkedHashMap::new));

        int maxPage = snapshot.suspects().isEmpty() ? 0 : (snapshot.suspects().size() - 1) / PAGE_SIZE;
        int currentPage = Math.min(Math.max(0, snapshot.requestedPage()), maxPage);
        state.page = currentPage;

        Inventory inventory = Bukkit.createInventory(new SusInventoryHolder(), 54,
                ColorUtil.colorize(plugin.getConfig().getString("settings.gui-title")));

        int startIndex = currentPage * PAGE_SIZE;
        int endIndex = Math.min(startIndex + PAGE_SIZE, snapshot.suspects().size());
        int slot = 0;

        String suspectName = plugin.getConfig().getString("items.suspect-name");
        List<String> suspectLore = plugin.getConfig().getStringList("items.suspect-lore");
        for (int index = startIndex; index < endIndex; index++) {
            inventory.setItem(slot++, ItemFactory.suspectHead(snapshot.suspects().get(index), suspectName, suspectLore));
        }

        if (snapshot.suspects().isEmpty()) {
            inventory.setItem(22, ItemFactory.navigation(
                    Material.BARRIER,
                    plugin.getConfig().getString("items.empty-name"),
                    replacePlaceholders(plugin.getConfig().getStringList("items.empty-lore"), Map.of(
                            "%search%", snapshot.searchPlayer() == null ? "Tất cả" : snapshot.searchPlayer(),
                            "%check%", snapshot.activeCheck() == null ? "Tất cả" : snapshot.activeCheck(),
                            "%sort%", snapshot.sortMode().displayName()
                    ))
            ));
        }

        if (currentPage > 0) {
            inventory.setItem(45, ItemFactory.navigation(
                    Material.ARROW,
                    plugin.getConfig().getString("items.previous-name"),
                    plugin.getConfig().getStringList("items.previous-lore")
            ));
        }

        inventory.setItem(48, ItemFactory.navigation(
                Material.COMPARATOR,
                plugin.getConfig().getString("items.sort-name"),
                replacePlaceholders(plugin.getConfig().getStringList("items.sort-lore"), Map.of(
                        "%sort%", snapshot.sortMode().displayName(),
                        "%search%", snapshot.searchPlayer() == null ? "Tất cả" : snapshot.searchPlayer()
                ))
        ));

        inventory.setItem(49, ItemFactory.navigation(
                Material.ANVIL,
                plugin.getConfig().getString("items.refresh-name"),
                plugin.getConfig().getStringList("items.refresh-lore")
        ));

        inventory.setItem(50, ItemFactory.navigation(
                Material.BOOK,
                plugin.getConfig().getString("items.check-filter-name"),
                replacePlaceholders(plugin.getConfig().getStringList("items.check-filter-lore"), Map.of(
                        "%check%", snapshot.activeCheck() == null ? "Tất cả" : snapshot.activeCheck(),
                        "%count%", String.valueOf(snapshot.availableChecks().size())
                ))
        ));

        if (currentPage < maxPage) {
            inventory.setItem(53, ItemFactory.navigation(
                    Material.ARROW,
                    plugin.getConfig().getString("items.next-name"),
                    plugin.getConfig().getStringList("items.next-lore")
            ));
        }

        if (viewer.getOpenInventory().getTopInventory().getHolder() instanceof SusInventoryHolder) {
            viewer.getOpenInventory().getTopInventory().setContents(inventory.getContents());
        } else {
            viewer.openInventory(inventory);
        }

        if (clickSound) {
            play(viewer, plugin.getConfig().getString("settings.click-sound", "UI_BUTTON_CLICK"));
        }
    }

    private List<String> replacePlaceholders(List<String> lines, Map<String, String> replacements) {
        List<String> result = new ArrayList<>(lines.size());
        for (String line : lines) {
            String resolved = line;
            for (Map.Entry<String, String> entry : replacements.entrySet()) {
                resolved = resolved.replace(entry.getKey(), entry.getValue());
            }
            result.add(resolved);
        }
        return result;
    }

    private String normalizeSelectedCheck(String selectedCheck, List<String> availableChecks) {
        if (selectedCheck == null || selectedCheck.isBlank()) {
            return null;
        }
        for (String check : availableChecks) {
            if (check.equalsIgnoreCase(selectedCheck)) {
                return check;
            }
        }
        return null;
    }

    private boolean containsIgnoreCase(Collection<String> checks, String selectedCheck) {
        for (String check : checks) {
            if (check.equalsIgnoreCase(selectedCheck)) {
                return true;
            }
        }
        return false;
    }

    private ViewerState state(UUID uniqueId) {
        return viewerStates.computeIfAbsent(uniqueId, ignored -> new ViewerState());
    }

    public void play(Player player, String soundName) {
        try {
            player.playSound(player.getLocation(), Sound.valueOf(soundName), 1.0F, 1.0F);
        } catch (IllegalArgumentException ignored) {
        }
    }

    private enum SortMode {
        DEFAULT("Nhiều flag + gần nhất"),
        NEWEST("Gần nhất"),
        OLDEST("Lâu nhất");

        private final String displayName;

        SortMode(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }

        public SortMode next() {
            return switch (this) {
                case DEFAULT -> NEWEST;
                case NEWEST -> OLDEST;
                case OLDEST -> DEFAULT;
            };
        }
    }

    private static final class ViewerState {
        private int page;
        private SortMode sortMode = SortMode.DEFAULT;
        private String selectedCheck;
        private String searchPlayer;
        private List<String> availableChecks = List.of();
        private Map<UUID, SuspectEntry> visibleEntries = Map.of();
        private final AtomicLong refreshSequence = new AtomicLong();
        private volatile long currentRefreshId;

        private long nextRefreshId() {
            this.currentRefreshId = refreshSequence.incrementAndGet();
            return this.currentRefreshId;
        }

        private long currentRefreshId() {
            return currentRefreshId;
        }

        private ViewerStateSnapshot snapshot(long requestId) {
            return new ViewerStateSnapshot(page, sortMode, selectedCheck, searchPlayer, requestId);
        }
    }

    private record ViewerStateSnapshot(int page, SortMode sortMode, String selectedCheck, String searchPlayer, long requestId) {
    }

    private record GuiSnapshot(
            List<SuspectEntry> suspects,
            List<String> availableChecks,
            String activeCheck,
            int requestedPage,
            SortMode sortMode,
            String searchPlayer,
            long requestId
    ) {
    }

    private static final class AggregateSuspect {
        private final UUID uniqueId;
        private String playerName;
        private final Set<String> sources = new LinkedHashSet<>();
        private final Set<String> checks = new LinkedHashSet<>();
        private int totalFlags;
        private long lastFlagAt;
        private String lastCheck;

        private AggregateSuspect(UUID uniqueId, String playerName) {
            this.uniqueId = uniqueId;
            this.playerName = playerName;
        }

        private void mergeGrim(GrimSnapshotRecord record, String onlineName) {
            if (onlineName != null && !onlineName.isBlank()) {
                this.playerName = onlineName;
            }
            sources.add("GrimAC");
            mergeChecks(record.checks(), record.lastCheck(), record.lastFlagAt());
            totalFlags += record.totalFlags();
        }

        private void mergeTotem(TotemGuardSnapshotRecord record, String onlineName) {
            if (onlineName != null && !onlineName.isBlank()) {
                this.playerName = onlineName;
            } else if ((playerName == null || playerName.isBlank()) && record.playerName() != null) {
                this.playerName = record.playerName();
            }
            sources.add("TotemGuard");
            mergeChecks(record.checks(), record.lastCheck(), record.lastFlagAt());
            totalFlags += record.totalFlags();
        }

        private void mergeChecks(Set<String> newChecks, String candidateLastCheck, long candidateLastFlagAt) {
            if (newChecks != null) {
                checks.addAll(newChecks);
            }
            if (candidateLastFlagAt >= lastFlagAt) {
                lastFlagAt = candidateLastFlagAt;
                if (candidateLastCheck != null && !candidateLastCheck.isBlank()) {
                    lastCheck = candidateLastCheck;
                }
            }
        }

        private Set<String> checks() {
            return checks;
        }

        private SuspectEntry toEntry() {
            return new SuspectEntry(
                    uniqueId,
                    playerName,
                    summarizeSources(sources),
                    orderedChecks(),
                    lastCheck,
                    totalFlags,
                    lastFlagAt
            );
        }

        private String summarizeSources(Set<String> values) {
            List<String> sorted = values.stream()
                    .filter(value -> value != null && !value.isBlank())
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .toList();
            if (sorted.isEmpty()) {
                return "Unknown";
            }
            return String.join(", ", sorted);
        }

        private List<String> orderedChecks() {
            List<String> ordered = checks.stream()
                    .filter(value -> value != null && !value.isBlank())
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .collect(Collectors.toCollection(ArrayList::new));
            if (lastCheck != null && !lastCheck.isBlank()) {
                for (int i = 0; i < ordered.size(); i++) {
                    if (ordered.get(i).equalsIgnoreCase(lastCheck)) {
                        String latest = ordered.remove(i);
                        ordered.add(0, latest);
                        break;
                    }
                }
            }
            return List.copyOf(ordered);
        }
    }
}
