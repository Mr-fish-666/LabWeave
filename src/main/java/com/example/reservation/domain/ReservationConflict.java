package com.example.reservation.domain;

public class ReservationConflict extends RuntimeException {
    public ReservationConflict(String message) {
        super(message);
    }
}