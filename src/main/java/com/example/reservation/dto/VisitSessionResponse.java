package com.example.reservation.dto;

import com.example.reservation.domain.TimeSlot;

import java.time.LocalDate;

public record VisitSessionResponse(long sessionId, LocalDate visitDate, TimeSlot timeSlot,
                                   int maxVisitors, long confirmedVisitors, long remainingSeats,
                                   long waitlistCount, String status) {}
