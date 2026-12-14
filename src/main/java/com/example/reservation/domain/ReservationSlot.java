package com.example.reservation.domain;

import java.time.LocalDate;

public record ReservationSlot(LocalDate date, TimeSlot timeSlot) {}
