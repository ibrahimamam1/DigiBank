package com.digibank.identity.web;

import com.digibank.identity.security.AuthenticatedUser;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Role-gated verification endpoint for Compliance Back-Office access control.
 */
@RestController
@RequestMapping("/api/v1/compliance")
public class ComplianceAccessController {

    @GetMapping("/status")
    @PreAuthorize("hasAnyRole('COMPLIANCE_OFFICER', 'ADMIN')")
    public Map<String, Object> status(@AuthenticationPrincipal AuthenticatedUser user) {
        return Map.of(
                "portal", "COMPLIANCE_WORKBENCH",
                "officerEmail", user.getEmail(),
                "role", user.getRole().name()
        );
    }
}
