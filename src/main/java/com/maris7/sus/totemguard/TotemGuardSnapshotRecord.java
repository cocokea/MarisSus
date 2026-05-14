package com.maris7.sus.totemguard;

import java.util.Set;
import java.util.UUID;

public record TotemGuardSnapshotRecord(
        UUID uniqueId,
        String playerName,
        String lastCheck,
        Set<String> checks,
        int totalFlags,
        long lastFlagAt
) {
}
