package com.digibank.events.web;

import com.digibank.events.service.SseBrokerService;
import com.digibank.identity.security.AuthenticatedUser;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Authenticated Server-Sent Events endpoint for live transfer, balance, and compliance updates.
 */
@RestController
@RequestMapping("/api/v1/events")
public class EventStreamController {

    private final SseBrokerService sseBrokerService;

    public EventStreamController(SseBrokerService sseBrokerService) {
        this.sseBrokerService = sseBrokerService;
    }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@AuthenticationPrincipal AuthenticatedUser user) {
        return sseBrokerService.register(user.getUserId(), user.getRole());
    }
}
