package com.example.reservation.dto;

import java.util.List;

public record VisitSessionListResponse(List<VisitSessionResponse> sessions) {
    public VisitSessionListResponse {
        sessions = List.copyOf(sessions);
    }
}
