package com.example.reservation.controller;

import com.example.reservation.security.UserPrincipal;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import com.example.reservation.dto.CreateVisitRegistrationResponse;
import com.example.reservation.dto.VisitSessionListResponse;
import com.example.reservation.dto.VisitSessionResponse;
import com.example.reservation.service.VisitSessionQueryService;
import com.example.reservation.service.VisitWorkflowService;

import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/visit-sessions")
public class VisitController {

    private final VisitWorkflowService visitWorkflowService;

    private final VisitSessionQueryService visitSessionQueries;

    public VisitController(VisitWorkflowService visitWorkflowService, VisitSessionQueryService visitSessionQueries) {
        this.visitWorkflowService = visitWorkflowService;
        this.visitSessionQueries = visitSessionQueries;
    }

    @GetMapping
    public VisitSessionListResponse listUpcoming() {
        return visitSessionQueries.listUpcoming();
    }

    @GetMapping("/{sessionId}")
    public ResponseEntity<VisitSessionResponse> findSession(@PathVariable("sessionId") long sessionId) {
        VisitSessionResponse session = visitSessionQueries.findSession(sessionId);
        return session == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(session);
    }

    @PostMapping("/{sessionId}/registrations")
    public ResponseEntity<CreateVisitRegistrationResponse> register(
            @PathVariable("sessionId") long sessionId,
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestBody(required = false) JsonNode request) {
        if (request != null && (!request.isObject() || !request.isEmpty())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Visit registration does not accept request fields");
        }
        VisitWorkflowService.Registration result = visitWorkflowService.register(sessionId, principal.userId());

        CreateVisitRegistrationResponse response =
                new CreateVisitRegistrationResponse(
                        result.id(),
                        result.waitlisted()
                );

        return ResponseEntity
                .status(HttpStatus.CREATED)
                .body(response);
    }

    @DeleteMapping("/{sessionId}/attendees/me")
    public ResponseEntity<Void> cancelAttendance(
            @PathVariable("sessionId") long sessionId,
            @AuthenticationPrincipal UserPrincipal principal) {

        visitWorkflowService.cancelAttendance(sessionId, principal.userId());

        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{sessionId}/waitlist/me")
    public ResponseEntity<Void> cancelWaitlist(
            @PathVariable("sessionId") long sessionId,
            @AuthenticationPrincipal UserPrincipal principal) {

        visitWorkflowService.cancelWaitlist(sessionId, principal.userId());

        return ResponseEntity.noContent().build();
    }
}