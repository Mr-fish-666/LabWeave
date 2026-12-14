package com.example.reservation.mapper;

import com.example.reservation.dto.VisitSessionResponse;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface VisitSessionQueryMapper {
    String SESSION_SUMMARY = """
        SELECT s.id AS session_id, s.visit_date, s.time_slot, s.max_visitors,
               COALESCE(attendees.total, 0) AS confirmed_visitors,
               GREATEST(s.max_visitors - COALESCE(attendees.total, 0), 0) AS remaining_seats,
               COALESCE(waitlist.total, 0) AS waitlist_count, s.status
        FROM target_sessions s
        LEFT JOIN (
            SELECT a.visit_session_id, COUNT(*) AS total
            FROM visit_attendees a JOIN target_sessions target ON target.id = a.visit_session_id
            WHERE a.attendee_status = 'CONFIRMED'
            GROUP BY a.visit_session_id
        ) attendees ON attendees.visit_session_id = s.id
        LEFT JOIN (
            SELECT w.visit_session_id, COUNT(*) AS total
            FROM visit_waitlist w JOIN target_sessions target ON target.id = w.visit_session_id
            WHERE w.waitlist_status = 'WAITING'
            GROUP BY w.visit_session_id
        ) waitlist ON waitlist.visit_session_id = s.id
        """;

    @Select("""
        WITH target_sessions AS (
            SELECT s.id, s.visit_date, s.time_slot, s.max_visitors, s.status, t.sort_order
            FROM visit_sessions s JOIN time_slot_definitions t ON t.slot_code = s.time_slot
            WHERE s.status = 'OPEN' AND s.visit_date >= CURRENT_DATE
              AND TIMESTAMP(s.visit_date, t.start_time) > CURRENT_TIMESTAMP
        )
        """ + SESSION_SUMMARY + "ORDER BY s.visit_date, s.sort_order, s.id")
    List<VisitSessionResponse> listUpcoming();

    @Select("""
        WITH target_sessions AS (
            SELECT id, visit_date, time_slot, max_visitors, status
            FROM visit_sessions WHERE id = #{sessionId}
        )
        """ + SESSION_SUMMARY)
    VisitSessionResponse findSession(long sessionId);
}
