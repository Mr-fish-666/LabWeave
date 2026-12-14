package com.example.reservation.dto;

import com.example.reservation.domain.TimeSlot;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

public record LabClosureRequest(
        @NotNull
        LocalDate reservationDate,

        @NotNull
        TimeSlot timeSlot,

        boolean closed,

        @Size(max = 500)
        String reason
) {}
