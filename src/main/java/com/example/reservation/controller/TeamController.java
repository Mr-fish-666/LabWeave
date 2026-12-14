
package com.example.reservation.controller;

import com.example.reservation.dto.CreateFacilityRequest;
import com.example.reservation.dto.CreateFacilityRequestResponse;
import com.example.reservation.dto.CreateTeamRequest;
import com.example.reservation.dto.CreateTeamResponse;
import com.example.reservation.dto.JoinTeamResponse;
import com.example.reservation.security.UserPrincipal;
import com.example.reservation.service.ResourceWorkflowService;
import com.example.reservation.service.TeamWorkflowService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/teams")
public class TeamController {

    private final TeamWorkflowService teamWorkflowService;

    private final ResourceWorkflowService resourceWorkflowService;

    public TeamController(TeamWorkflowService teamWorkflowService, ResourceWorkflowService resourceWorkflowService) {
        this.teamWorkflowService = teamWorkflowService;
        this.resourceWorkflowService = resourceWorkflowService;
    }

    @PostMapping
    public ResponseEntity<CreateTeamResponse> createTeam(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody CreateTeamRequest request) {

        TeamWorkflowService.Result result =
                teamWorkflowService.create(
                        principal.userId(),
                        request.instrumentId(),
                        request.reservationDate(),
                        request.timeSlot()
                );

        CreateTeamResponse response = new CreateTeamResponse(
                result.teamId(),
                result.bookingStatus()
        );

        return ResponseEntity
                .status(HttpStatus.CREATED)
                .body(response);
    }

    @PostMapping("/{teamId}/members")
    public ResponseEntity<JoinTeamResponse> joinTeam(
            @PathVariable("teamId") Long teamId,
            @AuthenticationPrincipal UserPrincipal principal) {

        TeamWorkflowService.Result result =
                teamWorkflowService.join(teamId, principal.userId());

        JoinTeamResponse response = new JoinTeamResponse(
                result.teamId(),
                result.bookingStatus()
        );

        return ResponseEntity.ok(response);
    }

    @PostMapping("/{teamId}/facility-requests")
    public ResponseEntity<CreateFacilityRequestResponse> requestFacility(
            @PathVariable("teamId") long teamId,
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody CreateFacilityRequest request) {

        long requestId = resourceWorkflowService.requestWhileForming(
                teamId, principal.userId(), request.facilityCategoryId(), request.quantity());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new CreateFacilityRequestResponse(requestId, "PENDING"));
    }

    @DeleteMapping("/{teamId}/members/me")
    public ResponseEntity<Void> leaveTeam(
            @PathVariable("teamId") Long teamId,
            @AuthenticationPrincipal UserPrincipal principal) {

        teamWorkflowService.leave(teamId, principal.userId());

        return ResponseEntity.noContent().build();
    }
}
