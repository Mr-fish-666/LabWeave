package com.example.reservation.dto;

public record CreateVisitRegistrationResponse(
        long registrationId,
        boolean waitlisted
) {
}