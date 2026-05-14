package com.maris7.sus.model;

import java.util.List;
import java.util.UUID;

public record SuspectEntry(
        UUID uniqueId,
        String playerName,
        String source,
        List<String> checks,
        String lastCheck,
        int totalFlags,
        long lastFlagAt
) {
}
