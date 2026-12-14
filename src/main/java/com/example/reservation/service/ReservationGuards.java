package com.example.reservation.service;

import com.example.reservation.domain.ReservationConflict;
import com.example.reservation.domain.ReservationSlot;
import com.example.reservation.domain.TimeSlot;
import com.example.reservation.mapper.ReservationGuardMapper;
import com.example.reservation.mapper.ReservationGuardMapper.ExperimentPermission;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Collection;
import java.util.Comparator;

@Component
class ReservationGuards {
    private final ReservationGuardMapper mapper;

    ReservationGuards(ReservationGuardMapper mapper) {
        this.mapper = mapper;
    }

    LocalTime lock(LocalDate date, TimeSlot slot) {
        return lock(new ReservationSlot(date, slot));
    }

    LocalTime lock(ReservationSlot key) {
        requireTransaction();
        LocalTime startsAt = key.timeSlot() == null ? null : mapper.slotStart(key.timeSlot());
        if (key.date() == null || startsAt == null) {
            throw new ReservationConflict("A reservation date and fixed time slot are required");
        }
        mapper.acquireSlot(key);
        return startsAt;
    }

    void lockAll(Collection<ReservationSlot> slots) {
        slots.stream().distinct()
                .sorted(Comparator.comparing(ReservationSlot::date).thenComparing(ReservationSlot::timeSlot))
                .forEach(this::lock);
    }

    ExperimentPermission lockExperimentForUse(long userId) {
        requireTransaction();
        return mapper.lockExperimentForUse(userId);
    }

    void requireExperiment(ExperimentPermission permission) {
        if (permission != null && "ACTIVE".equals(permission.status())) {
            LocalDateTime now = currentTime();
            if (!now.isBefore(permission.validFrom())
                    && (permission.validUntil() == null || now.isBefore(permission.validUntil()))) {
                return;
            }
        }
        throw new AccessDeniedException("Active EXPERIMENT permission required");
    }

    private void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A database transaction is required");
        }
    }

    LocalDateTime currentTime() {
        return mapper.currentTime();
    }

    void lockVisitForRegistration(long userId) {
        requireTransaction();
        if (mapper.lockVisitForRegistration(userId) == null) {
            throw new AccessDeniedException("Active VISIT permission required");
        }
    }

    void requireVisit(long userId) {
        if (!hasVisitPermission(userId)) {
            throw new AccessDeniedException("Active VISIT permission required");
        }
    }

    boolean hasVisitPermission(long userId) {
        return mapper.activeVisitPermission(userId) != null;
    }

    void administrator(long userId) {
        if (!isAdministrator(userId)) {
            throw new AccessDeniedException("Administrator required");
        }
    }

    boolean isAdministrator(long userId) {
        return mapper.activeAdministrator(userId) != null;
    }

    long insertedId() {
        return mapper.insertedId();
    }
}
