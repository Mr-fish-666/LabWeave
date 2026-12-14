package com.example.reservation.dto;

import com.example.reservation.domain.TimeSlot;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

public record MaintenanceRequest(
        @NotNull
        LocalDate reservationDate,

        @NotNull
        TimeSlot timeSlot,

        boolean scheduled,

        @Size(max = 500)
        String reason
) {}