package com.example.reservation.domain;

import com.fasterxml.jackson.annotation.JsonCreator;
import tools.jackson.databind.JsonNode;

public enum TimeSlot {
    MORNING,
    AFTERNOON,
    EVENING;

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static TimeSlot fromJson(JsonNode value) {
        if (!value.isString()) {
            throw new IllegalArgumentException("Time slot must be a string");
        }
        return valueOf(value.asString());
    }
}
