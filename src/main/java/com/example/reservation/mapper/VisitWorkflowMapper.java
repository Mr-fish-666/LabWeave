package com.example.reservation.mapper;

import com.example.reservation.domain.ReservationSlot;
import com.example.reservation.domain.TimeSlot;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.util.List;

public interface VisitWorkflowMapper {
    record Session(long id, LocalDate date, TimeSlot slot, int capacity, String status) {}
    record Candidate(long id, long registrationId, long attendee, long registrationSession) {}
    record AffectedSession(long id, LocalDate date, TimeSlot timeSlot) {
        public ReservationSlot slot() {
            return new ReservationSlot(date, timeSlot);
        }
    }

    @Insert("""
        INSERT INTO visit_sessions (visit_date, time_slot, max_visitors, status, created_by)
        VALUES (#{date}, #{slot}, #{capacity}, 'OPEN', #{operator})
        """)
    void create(long operator, LocalDate date, TimeSlot slot, int capacity);

    @Select("SELECT visit_date AS date, time_slot FROM visit_sessions WHERE id = #{id}")
    ReservationSlot findSlot(long id);

    @Select("SELECT id, visit_date, time_slot, max_visitors, status FROM visit_sessions WHERE id = #{id} FOR UPDATE")
    Session lockSession(long id);

    @Select("""
        SELECT permission_status FROM user_permissions
        WHERE user_id = #{user} AND permission_type = 'VISIT'
        FOR UPDATE
        """)
    String lockVisitPermission(long user);

    @Update("""
        UPDATE user_permissions
        SET permission_status = 'REVOKED', revoked_at = CURRENT_TIMESTAMP, revoked_by = #{operator}
        WHERE user_id = #{user} AND permission_type = 'VISIT' AND permission_status = 'ACTIVE'
        """)
    void revokeVisit(long user, long operator);

    @Insert("""
        INSERT INTO user_permissions (user_id, permission_type, granted_by)
        SELECT id, 'VISIT', #{operator} FROM users WHERE id = #{user}
        ON DUPLICATE KEY UPDATE id = user_permissions.id
        """)
    void grantVisitIfAbsent(long user, long operator);

    @Update("""
        UPDATE user_permissions
        SET permission_status = 'ACTIVE', granted_by = #{operator}, granted_at = CURRENT_TIMESTAMP,
            valid_from = CURRENT_TIMESTAMP, valid_until = NULL, revoked_by = NULL, revoked_at = NULL
        WHERE user_id = #{user} AND permission_type = 'VISIT' AND permission_status = 'REVOKED'
        """)
    void restoreVisit(long user, long operator);

    @Select("""
        SELECT s.id, s.visit_date AS date, s.time_slot
        FROM (
            SELECT visit_session_id FROM visit_attendees
            WHERE attendee_user_id = #{user} AND attendee_status = 'CONFIRMED'
            UNION
            SELECT visit_session_id FROM visit_waitlist
            WHERE attendee_user_id = #{user} AND waitlist_status = 'WAITING'
        ) affected
        JOIN visit_sessions s ON s.id = affected.visit_session_id
        JOIN time_slot_definitions t ON t.slot_code = s.time_slot
        WHERE TIMESTAMP(s.visit_date, t.start_time) > CURRENT_TIMESTAMP
        ORDER BY s.id
        """)
    List<AffectedSession> upcomingActiveSessions(long user);

    @Select("""
        SELECT TIMESTAMP(s.visit_date, t.start_time) > CURRENT_TIMESTAMP
        FROM visit_sessions s JOIN time_slot_definitions t ON t.slot_code = s.time_slot
        WHERE s.id = #{session}
        """)
    boolean hasNotStarted(long session);

    @Select("SELECT COUNT(*) FROM visit_attendees WHERE visit_session_id = #{session} AND attendee_status = 'CONFIRMED'")
    int attendance(long session);

    @Select("""
        SELECT EXISTS (
            SELECT 1 FROM visit_attendees
            WHERE visit_session_id = #{session} AND attendee_user_id = #{user} AND attendee_status = 'CONFIRMED'
        ) OR EXISTS (
            SELECT 1 FROM visit_waitlist
            WHERE visit_session_id = #{session} AND attendee_user_id = #{user} AND waitlist_status = 'WAITING'
        )
        """)
    boolean hasActiveRegistration(long session, long user);

    @Select("""
        SELECT EXISTS (
            SELECT 1 FROM visit_attendees
            WHERE visit_session_id = #{session} AND attendee_user_id = #{user} AND attendee_status = 'CONFIRMED'
        )
        """)
    boolean hasConfirmedAttendee(long session, long user);

    @Insert("""
        INSERT INTO visit_registrations (visit_session_id, operator_user_id) VALUES (#{session}, #{operator})
        """)
    void register(long session, long operator);

    @Insert("""
        INSERT INTO visit_attendees (visit_session_id, registration_id, attendee_user_id, attendee_status)
        SELECT visit_session_id, id, #{user}, 'CONFIRMED' FROM visit_registrations WHERE id = #{registration}
        """)
    void confirm(long registration, long user);

    @Select("SELECT COALESCE(MAX(queue_position), 0) FROM visit_waitlist WHERE visit_session_id = #{session}")
    long latestPosition(long session);

    @Insert("""
        INSERT INTO visit_waitlist (visit_session_id, registration_id, attendee_user_id, queue_position, waitlist_status)
        SELECT visit_session_id, id, #{user}, #{position}, 'WAITING' FROM visit_registrations WHERE id = #{registration}
        """)
    void queue(long registration, long user, long position);

    @Select("""
        SELECT w.id, w.registration_id, w.attendee_user_id, r.visit_session_id
        FROM visit_waitlist w JOIN visit_registrations r ON r.id = w.registration_id
        WHERE w.visit_session_id = #{session} AND w.waitlist_status = 'WAITING'
        ORDER BY w.queue_position LIMIT 1 FOR UPDATE
        """)
    Candidate firstWaiting(long session);

    @Update("UPDATE visit_waitlist SET waitlist_status = #{status} WHERE id = #{id} AND waitlist_status = 'WAITING'")
    void finishWaiting(long id, String status);

    @Update("""
        UPDATE visit_attendees a JOIN visit_registrations r ON r.id = a.registration_id
        SET a.attendee_status = 'CANCELLED'
        WHERE a.visit_session_id = #{session} AND r.visit_session_id = #{session}
          AND a.attendee_user_id = #{user} AND a.attendee_status = 'CONFIRMED'
        """)
    int cancel(long session, long user);

    @Select("""
        SELECT EXISTS (SELECT 1 FROM visit_blocked_instruments WHERE visit_session_id = #{session} AND instrument_id = #{instrument})
        """)
    boolean alreadyBlocked(long session, long instrument);

    @Insert("""
        INSERT INTO visit_blocked_instruments (visit_session_id, instrument_id) VALUES (#{session}, #{instrument})
        """)
    void blockInstrument(long session, long instrument);

    @Select("""
        SELECT waitlist_status FROM visit_waitlist
        WHERE visit_session_id = #{session} AND attendee_user_id = #{user}
        ORDER BY queue_position DESC LIMIT 1
    """)
    String latestWaitlistStatus(long session, long user);


    @Update("""
        UPDATE visit_waitlist
        SET waitlist_status = #{status}
        WHERE visit_session_id = #{session} AND attendee_user_id = #{user} AND waitlist_status = 'WAITING'
    """)
    int changeWaiting(long session, long user, String status);
}
