package com.example.reservation.dto;

import com.example.reservation.domain.TimeSlot;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.time.LocalDate;

public record CreateVisitSessionRequest(

        @NotNull
        LocalDate visitDate,

        @NotNull
        TimeSlot timeSlot,

        @NotNull
        @Positive
        Integer maxVisitors

) {
}