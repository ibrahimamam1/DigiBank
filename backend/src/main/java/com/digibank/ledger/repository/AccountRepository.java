package com.digibank.ledger.repository;

import com.digibank.ledger.domain.Account;
import com.digibank.ledger.domain.AccountCategory;
import com.digibank.ledger.domain.AccountStatus;
import com.digibank.ledger.domain.AccountType;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Persistence gateway for accounts, including deterministic sorted-ID pessimistic locking.
 */
public interface AccountRepository extends JpaRepository<Account, UUID> {

    List<Account> findByOwnerUserIdOrderByCreatedAtAsc(UUID ownerUserId);

    List<Account> findByOwnerUserIdAndStatusNotOrderByCreatedAtAsc(UUID ownerUserId, AccountStatus status);

    Optional<Account> findByAccountNumber(String accountNumber);

    Optional<Account> findByAccountCategoryAndAccountTypeAndCurrency(
            AccountCategory category,
            AccountType type,
            String currency
    );

    @Query("""
            SELECT a.id AS id, a.ownerUserId AS ownerUserId, a.accountCategory AS accountCategory,
                   a.accountNumber AS accountNumber, a.currency AS currency
            FROM Account a
            WHERE a.id = :id
            """)
    Optional<AccountMeta> findMetaById(@Param("id") UUID id);

    @Query("""
            SELECT a.id AS id
            FROM Account a
            WHERE a.accountCategory = :category
              AND a.accountType = :type
              AND a.currency = :currency
            """)
    Optional<UUID> findInternalAccountId(
            @Param("category") AccountCategory category,
            @Param("type") AccountType type,
            @Param("currency") String currency
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM Account a WHERE a.id IN :ids ORDER BY a.id ASC")
    List<Account> findAllByIdInOrderByIdAscForUpdate(@Param("ids") Collection<UUID> ids);

    interface AccountMeta {
        UUID getId();

        UUID getOwnerUserId();

        AccountCategory getAccountCategory();

        String getAccountNumber();

        String getCurrency();
    }
}
