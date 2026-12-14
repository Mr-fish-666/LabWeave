package com.example.reservation.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record CreateFacilityRequest(
        @NotNull @Positive Long facilityCategoryId,
        @NotNull @Positive Integer quantity
) {}
