package com.digibank.accounts.web;

import com.digibank.accounts.service.VirtualCardService;
import com.digibank.accounts.web.AccountDtos.IssueCardRequest;
import com.digibank.accounts.web.AccountDtos.UpdateCardControlsRequest;
import com.digibank.accounts.web.AccountDtos.VirtualCardResponse;
import com.digibank.identity.security.AuthenticatedUser;
import jakarta.servlet.http.HttpServletRequest;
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
 * Customer endpoints for issuing and controlling virtual debit cards.
 */
@RestController
@RequestMapping("/api/v1/cards")
public class VirtualCardController {

    private final VirtualCardService virtualCardService;

    public VirtualCardController(VirtualCardService virtualCardService) {
        this.virtualCardService = virtualCardService;
    }

    @GetMapping
    public List<VirtualCardResponse> listCards(@AuthenticationPrincipal AuthenticatedUser user) {
        return virtualCardService.listCards(user.getUserId());
    }

    @PostMapping
    public ResponseEntity<VirtualCardResponse> issueCard(
            @AuthenticationPrincipal AuthenticatedUser user,
            @Valid @RequestBody IssueCardRequest request,
            HttpServletRequest httpRequest
    ) {
        VirtualCardResponse created = virtualCardService.issueCard(user.getUserId(), request, extractIp(httpRequest));
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PatchMapping("/{cardId}")
    public VirtualCardResponse updateControls(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID cardId,
            @Valid @RequestBody UpdateCardControlsRequest request,
            HttpServletRequest httpRequest
    ) {
        return virtualCardService.updateControls(user.getUserId(), cardId, request, extractIp(httpRequest));
    }

    private static String extractIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
