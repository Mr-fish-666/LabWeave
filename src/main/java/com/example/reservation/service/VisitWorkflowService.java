package com.example.reservation.service;

import com.example.reservation.domain.ReservationConflict;
import com.example.reservation.domain.ReservationSlot;
import com.example.reservation.domain.TimeSlot;
import com.example.reservation.mapper.TeamWorkflowMapper;
import com.example.reservation.mapper.VisitWorkflowMapper;
import com.example.reservation.mapper.VisitWorkflowMapper.AffectedSession;
import com.example.reservation.mapper.VisitWorkflowMapper.Candidate;
import com.example.reservation.mapper.VisitWorkflowMapper.Session;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class VisitWorkflowService {
    public record Registration(long id, boolean waitlisted) {}

    private final VisitWorkflowMapper visits;
    private final TeamWorkflowMapper teams;
    private final ReservationGuards guards;
    private final ApplicationEventPublisher events;

    VisitWorkflowService(VisitWorkflowMapper visits, TeamWorkflowMapper teams, ReservationGuards guards,
                         ApplicationEventPublisher events) {
        this.visits = visits;
        this.teams = teams;
        this.guards = guards;
        this.events = events;
    }

    public long createSession(long administrator, LocalDate date, TimeSlot slot, int capacity) {
        guards.lock(date, slot);
        guards.administrator(administrator);
        if (capacity <= 0) {
            throw new ReservationConflict("Visit capacity must be positive");
        }
        visits.create(administrator, date, slot, capacity);
        long session = guards.insertedId();
        sessionCountsChanged();
        return session;
    }

    public Registration register(long sessionId, long user) {
        guards.lockVisitForRegistration(user);
        Session session = lockSession(sessionId);
        guards.requireVisit(user);
        if (!"OPEN".equals(session.status())) {
            throw new ReservationConflict("Session is not open");
        }
        if (visits.hasActiveRegistration(sessionId, user)) {
            throw new ReservationConflict("Attendee already has an active registration for this session");
        }
        fillVacancies(session);
        boolean waitlisted = visits.attendance(sessionId) >= session.capacity();
        visits.register(sessionId, user);
        long registration = guards.insertedId();
        if (waitlisted) {
            visits.queue(registration, user, Math.incrementExact(visits.latestPosition(sessionId)));
        } else {
            visits.confirm(registration, user);
        }
        sessionCountsChanged();
        return new Registration(registration, waitlisted);
    }

    public void revokeVisitPermission(long administrator, long user) {
        guards.administrator(administrator);
        if (visits.lockVisitPermission(user) == null) {
            return;
        }

        // An eligibility lock prevents new registrations for this user during discovery.
        // Read attendance and waitlist in one snapshot so a concurrent promotion cannot hide a session.
        var sessions = visits.upcomingActiveSessions(user);
        guards.lockAll(sessions.stream().map(AffectedSession::slot).toList());
        visits.revokeVisit(user, administrator);
        boolean countsChanged = false;
        for (AffectedSession affected : sessions) {
            Session session = lockSessionAt(affected.id(), affected.slot());
            if (!visits.hasNotStarted(session.id())) {
                continue;
            }
            int invalidated = visits.changeWaiting(session.id(), user, "INELIGIBLE");
            int cancelled = visits.cancel(session.id(), user);
            countsChanged |= invalidated > 0 || cancelled > 0;
            if (cancelled == 1 && "OPEN".equals(session.status())) {
                fillVacancies(session);
            }
        }
        if (countsChanged) {
            sessionCountsChanged();
        }
    }

    public void grantVisitPermission(long administrator, long user) {
        guards.administrator(administrator);
        visits.grantVisitIfAbsent(user, administrator);
        if (visits.lockVisitPermission(user) == null) {
            throw new ReservationConflict("User does not exist");
        }
        visits.restoreVisit(user, administrator);
    }

    public void cancelAttendance(long sessionId, long attendee) {
        Session session = lockSession(sessionId);
        if (!"OPEN".equals(session.status())) {
            throw new ReservationConflict("Session is not open");
        }
        if (visits.cancel(sessionId, attendee) == 1) {
            fillVacancies(session);
            sessionCountsChanged();
        } else if (visits.changeWaiting(sessionId, attendee, "CANCELLED") > 0) {
            sessionCountsChanged();
        }
    }

    public void blockInstrument(long sessionId, long administrator, long instrument) {
        Session session = lockSession(sessionId);
        guards.administrator(administrator);
        if (!"OPEN".equals(session.status()) || teams.instrumentOwner(instrument, session.date(), session.slot()) != null) {
            throw new ReservationConflict("Cannot block an occupied instrument or a closed visit session");
        }
        if (!visits.alreadyBlocked(sessionId, instrument)) {
            visits.blockInstrument(sessionId, instrument);
        }
    }

    private void fillVacancies(Session session) {
        int available = session.capacity() - visits.attendance(session.id());
        while (available > 0) {
            Candidate candidate = visits.firstWaiting(session.id());
            if (candidate == null) {
                return;
            }
            if (candidate.registrationSession() != session.id()) {
                throw new ReservationConflict("Waitlist registration belongs to another session");
            }
            // The slot serializes revocation cleanup. Never lock a candidate's permission here.
            if (!guards.hasVisitPermission(candidate.attendee())
                    || visits.hasConfirmedAttendee(session.id(), candidate.attendee())) {
                visits.finishWaiting(candidate.id(), "INELIGIBLE");
                continue;
            }
            visits.confirm(candidate.registrationId(), candidate.attendee());
            visits.finishWaiting(candidate.id(), "PROMOTED");
            available--;
        }
    }

    private Session lockSession(long id) {
        ReservationSlot slot = visits.findSlot(id);
        if (slot == null) {
            throw new ReservationConflict("Visit session does not exist");
        }
        guards.lock(slot);
        return lockSessionAt(id, slot);
    }

    private Session lockSessionAt(long id, ReservationSlot slot) {
        Session session = visits.lockSession(id);
        if (session == null || !slot.date().equals(session.date()) || session.slot() != slot.timeSlot()) {
            throw new ReservationConflict("Visit changed while waiting for the booking lock");
        }
        return session;
    }

    public void cancelWaitlist(long sessionId, long attendee) {
        lockSession(sessionId);
        if (visits.changeWaiting(sessionId, attendee, "CANCELLED") == 1) {
            sessionCountsChanged();
            return;
        }

        String status = visits.latestWaitlistStatus(sessionId, attendee);
        if ("CANCELLED".equals(status)) {
            return;
        }
        if ("PROMOTED".equals(status)) {
            throw new ReservationConflict("Waitlist entry has already been promoted; cancel attendance instead");
        }
        throw new ReservationConflict("No active waitlist entry");
    }

    private void sessionCountsChanged() {
        events.publishEvent(new VisitSessionCacheInvalidator.SessionsChanged());
    }
}
