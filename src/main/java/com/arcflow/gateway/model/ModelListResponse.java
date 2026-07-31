package com.arcflow.gateway.model;

import java.util.List;

public record ModelListResponse(String object, List<ModelInfo> data) {

    public record ModelInfo(String id, String object, long created, String ownedBy) {
    }
}
