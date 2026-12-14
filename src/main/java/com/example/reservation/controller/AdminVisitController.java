package com.example.reservation.controller;

import com.example.reservation.security.UserPrincipal;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import com.example.reservation.dto.CreateVisitSessionRequest;
import com.example.reservation.dto.CreateVisitSessionResponse;
import com.example.reservation.service.VisitWorkflowService;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/admin/visit-sessions")
public class AdminVisitController {

    private final VisitWorkflowService visitWorkflowService;

    public AdminVisitController(VisitWorkflowService visitWorkflowService) {
        this.visitWorkflowService = visitWorkflowService;
    }

    @PostMapping
    public ResponseEntity<CreateVisitSessionResponse> createSession(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody CreateVisitSessionRequest request) {

        long sessionId = visitWorkflowService.createSession(
                principal.userId(),
                request.visitDate(),
                request.timeSlot(),
                request.maxVisitors()
        );

        CreateVisitSessionResponse response =
                new CreateVisitSessionResponse(sessionId);

        return ResponseEntity
                .status(HttpStatus.CREATED)
                .body(response);
    }

    @PostMapping("/{sessionId}/blocked-instruments/{instrumentId}")
    public ResponseEntity<Void> blockInstrument(
            @PathVariable("sessionId") long sessionId,
            @PathVariable("instrumentId") long instrumentId,
            @AuthenticationPrincipal UserPrincipal principal) {

        visitWorkflowService.blockInstrument(
                sessionId,
                principal.userId(),
                instrumentId
        );

        return ResponseEntity.noContent().build();
    }
}