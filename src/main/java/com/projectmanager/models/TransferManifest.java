package com.projectmanager.models;

import java.time.Instant;
import java.util.Map;

public record TransferManifest(int schemaVersion, String exportId, String workspaceId, String name,
        String currency, String timezone, Instant exportedAt, String platform, String amountRepresentation,
        Map<String, Integer> counts) {
    public Workspace workspace() {
        return new Workspace(workspaceId, name, currency, timezone);
    }
}
