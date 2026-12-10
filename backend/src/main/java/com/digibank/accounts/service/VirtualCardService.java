package com.digibank.accounts.service;

import com.digibank.accounts.domain.VirtualCard;
import com.digibank.accounts.repository.VirtualCardRepository;
import com.digibank.accounts.web.AccountDtos.IssueCardRequest;
import com.digibank.accounts.web.AccountDtos.UpdateCardControlsRequest;
import com.digibank.accounts.web.AccountDtos.VirtualCardResponse;
import com.digibank.audit.service.AuditService;
import com.digibank.ledger.domain.Account;
import com.digibank.ledger.domain.AccountType;
import com.digibank.ledger.repository.AccountRepository;
import java.security.SecureRandom;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Manages virtual debit cards and optimistic-locked card spend/channel controls.
 */
@Service
public class VirtualCardService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final VirtualCardRepository cardRepository;
    private final AccountRepository accountRepository;
    private final AuditService auditService;

    public VirtualCardService(
            VirtualCardRepository cardRepository,
            AccountRepository accountRepository,
            AuditService auditService
    ) {
        this.cardRepository = cardRepository;
        this.accountRepository = accountRepository;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public List<VirtualCardResponse> listCards(UUID userId) {
        return cardRepository.findByOwnerUserIdOrderByCreatedAtDesc(userId).stream()
                .map(VirtualCardService::toResponse)
                .toList();
    }

    @Transactional
    public VirtualCardResponse issueCard(UUID userId, IssueCardRequest request, String ipAddress) {
        Account account = accountRepository.findById(request.accountId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found"));
        if (!account.isCustomerAccount() || !userId.equals(account.getOwnerUserId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied to account");
        }
        if (account.getAccountType() != AccountType.CHECKING) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Virtual debit cards can only be linked to CHECKING accounts"
            );
        }

        int lastFour = 1000 + SECURE_RANDOM.nextInt(9000);
        String maskedPan = "4532 •••• •••• " + lastFour;
        YearMonth expiry = YearMonth.now().plusYears(3);

        VirtualCard card = new VirtualCard(
                UUID.randomUUID(),
                account.getId(),
                userId,
                maskedPan,
                (short) expiry.getMonthValue(),
                (short) expiry.getYear(),
                request.dailyLimitMinor()
        );
        VirtualCard saved = cardRepository.saveAndFlush(card);

        auditService.record(
                userId,
                "CUSTOMER",
                ipAddress,
                "VIRTUAL_CARD_ISSUED",
                "VirtualCard",
                saved.getId().toString(),
                null,
                Map.of("accountId", account.getId().toString(), "maskedPan", maskedPan)
        );
        return toResponse(saved);
    }

    @Transactional
    public VirtualCardResponse updateControls(
            UUID userId,
            UUID cardId,
            UpdateCardControlsRequest request,
            String ipAddress
    ) {
        VirtualCard card = cardRepository.findByIdAndOwnerUserId(cardId, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Virtual card not found"));

        if (card.getVersion() != request.version()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Card controls were updated concurrently; please refresh"
            );
        }

        Map<String, Object> before = Map.of(
                "status", card.getStatus().name(),
                "dailyLimitMinor", card.getDailyLimitMinor(),
                "onlineEnabled", card.isOnlineEnabled(),
                "internationalEnabled", card.isInternationalEnabled(),
                "version", card.getVersion()
        );

        card.updateControls(
                request.status(),
                request.dailyLimitMinor(),
                request.onlineEnabled(),
                request.internationalEnabled()
        );
        VirtualCard saved = cardRepository.saveAndFlush(card);

        Map<String, Object> after = Map.of(
                "status", saved.getStatus().name(),
                "dailyLimitMinor", saved.getDailyLimitMinor(),
                "onlineEnabled", saved.isOnlineEnabled(),
                "internationalEnabled", saved.isInternationalEnabled(),
                "version", saved.getVersion()
        );
        auditService.record(
                userId,
                "CUSTOMER",
                ipAddress,
                "VIRTUAL_CARD_UPDATED",
                "VirtualCard",
                saved.getId().toString(),
                before,
                after
        );
        return toResponse(saved);
    }

    private static VirtualCardResponse toResponse(VirtualCard card) {
        return new VirtualCardResponse(
                card.getId(),
                card.getAccountId(),
                card.getMaskedPan(),
                card.getExpiryMonth(),
                card.getExpiryYear(),
                card.getStatus(),
                card.getDailyLimitMinor(),
                card.isOnlineEnabled(),
                card.isInternationalEnabled(),
                card.getVersion(),
                card.getCreatedAt(),
                card.getUpdatedAt()
        );
    }
}
