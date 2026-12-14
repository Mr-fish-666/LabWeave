package com.example.reservation.controller;

import com.example.reservation.security.UserPrincipal;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import com.example.reservation.dto.LabClosureRequest;
import com.example.reservation.dto.MaintenanceRequest;
import com.example.reservation.dto.TeamReviewResponse;
import com.example.reservation.service.ResourceWorkflowService;
import com.example.reservation.service.TeamWorkflowService;
import com.example.reservation.service.VisitWorkflowService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;


@RestController
@RequestMapping("/admin")
public class AdminController {

    private final TeamWorkflowService teamWorkflowService;
    private final ResourceWorkflowService resourceWorkflowService;
    private final VisitWorkflowService visitWorkflowService;

    public AdminController(
            TeamWorkflowService teamWorkflowService,
            ResourceWorkflowService resourceWorkflowService,
            VisitWorkflowService visitWorkflowService) {

        this.teamWorkflowService = teamWorkflowService;
        this.resourceWorkflowService = resourceWorkflowService;
        this.visitWorkflowService = visitWorkflowService;
    }

    /**
     * 管理员撤销用户的实验权限
     */
    @PostMapping("/users/{userId}/experiment-permission/revoke")
    public ResponseEntity<Void> revokeExperimentPermission(
            @PathVariable("userId") Long userId,
            @AuthenticationPrincipal UserPrincipal principal) {

        teamWorkflowService.revokeExperimentPermission(
                principal.userId(), userId
        );

        return ResponseEntity.noContent().build();
    }

    @PostMapping("/users/{userId}/experiment-permission/grant")
    public ResponseEntity<Void> grantExperimentPermission(
            @PathVariable("userId") long userId,
            @AuthenticationPrincipal UserPrincipal principal) {
        teamWorkflowService.grantExperimentPermission(principal.userId(), userId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/users/{userId}/visit-permission/revoke")
    public ResponseEntity<Void> revokeVisitPermission(
            @PathVariable("userId") long userId,
            @AuthenticationPrincipal UserPrincipal principal) {
        visitWorkflowService.revokeVisitPermission(principal.userId(), userId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/users/{userId}/visit-permission/grant")
    public ResponseEntity<Void> grantVisitPermission(
            @PathVariable("userId") long userId,
            @AuthenticationPrincipal UserPrincipal principal) {
        visitWorkflowService.grantVisitPermission(principal.userId(), userId);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/users/{userId}/experiment-permission/restore")
    public ResponseEntity<Void> restoreExperimentPermission(
            @PathVariable("userId") Long userId,
            @AuthenticationPrincipal UserPrincipal principal) {

        teamWorkflowService.restoreExperimentPermission(
                principal.userId(), userId
        );

        return ResponseEntity.noContent().build();
    }

    @PutMapping("/teams/{teamId}/members/{userId}/restore")
    public ResponseEntity<TeamReviewResponse> restoreMember(
            @PathVariable("teamId") Long teamId,
            @PathVariable("userId") Long userId,
            @AuthenticationPrincipal UserPrincipal principal) {

        TeamWorkflowService.Result result =
                teamWorkflowService.resolveReview(
                        teamId, principal.userId(), userId, true
                );

        return ResponseEntity.ok(
                new TeamReviewResponse(
                        result.teamId(),
                        result.bookingStatus()
                )
        );
    }

    @DeleteMapping("/teams/{teamId}/members/{userId}")
    public ResponseEntity<TeamReviewResponse> removeMember(
            @PathVariable("teamId") Long teamId,
            @PathVariable("userId") Long userId,
            @AuthenticationPrincipal UserPrincipal principal) {

        TeamWorkflowService.Result result =
                teamWorkflowService.resolveReview(
                        teamId, principal.userId(), userId, false
                );

        return ResponseEntity.ok(
                new TeamReviewResponse(
                        result.teamId(),
                        result.bookingStatus()
                )
        );
    }

    @PutMapping("/instruments/{instrumentId}/maintenance")
    public ResponseEntity<Void> setInstrumentMaintenance(
            @PathVariable Long instrumentId,
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody MaintenanceRequest request) {

        resourceWorkflowService.setInstrumentMaintenance(
                principal.userId(),
                instrumentId,
                request.reservationDate(),
                request.timeSlot(),
                request.scheduled(),
                request.reason()
        );

        return ResponseEntity.noContent().build();
    }

    @PutMapping("/facilities/{facilityId}/maintenance")
    public ResponseEntity<Void> setFacilityMaintenance(
            @PathVariable Long facilityId,
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody MaintenanceRequest request) {

        resourceWorkflowService.setFacilityMaintenance(
                principal.userId(),
                facilityId,
                request.reservationDate(),
                request.timeSlot(),
                request.scheduled(),
                request.reason()
        );

        return ResponseEntity.noContent().build();
    }

    @PutMapping("/lab-closures")
    public ResponseEntity<Void> setLabClosure(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody LabClosureRequest request) {

        resourceWorkflowService.setLabClosure(
                principal.userId(),
                request.reservationDate(),
                request.timeSlot(),
                request.closed(),
                request.reason()
        );

        return ResponseEntity.noContent().build();
    }
}