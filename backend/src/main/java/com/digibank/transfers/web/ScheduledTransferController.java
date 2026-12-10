package com.digibank.transfers.web;

import com.digibank.identity.security.AuthenticatedUser;
import com.digibank.transfers.service.ScheduledTransferService;
import com.digibank.transfers.web.TransferDtos.CreateScheduledTransferRequest;
import com.digibank.transfers.web.TransferDtos.ScheduledTransferResponse;
import com.digibank.transfers.web.TransferDtos.UpdateScheduleStatusRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Customer endpoints for recurring scheduled transfers.
 */
@RestController
@RequestMapping("/api/v1/scheduled-transfers")
public class ScheduledTransferController {

    private final ScheduledTransferService scheduledTransferService;

    public ScheduledTransferController(ScheduledTransferService scheduledTransferService) {
        this.scheduledTransferService = scheduledTransferService;
    }

    @GetMapping
    public List<ScheduledTransferResponse> list(@AuthenticationPrincipal AuthenticatedUser user) {
        return scheduledTransferService.list(user.getUserId());
    }

    @PostMapping
    public ResponseEntity<ScheduledTransferResponse> create(
            @AuthenticationPrincipal AuthenticatedUser user,
            @Valid @RequestBody CreateScheduledTransferRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED).body(scheduledTransferService.create(user.getUserId(), request));
    }

    @PatchMapping("/{scheduleId}/status")
    public ScheduledTransferResponse updateStatus(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID scheduleId,
            @Valid @RequestBody UpdateScheduleStatusRequest request
    ) {
        return scheduledTransferService.updateStatus(user.getUserId(), scheduleId, request);
    }
}
