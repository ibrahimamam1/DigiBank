package com.digibank.analytics.repository;

import com.digibank.analytics.domain.RecurringBill;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Persistence gateway for detected {@link RecurringBill} items.
 */
public interface RecurringBillRepository extends JpaRepository<RecurringBill, UUID> {

    List<RecurringBill> findByAccountIdOrderByNextDueDateAsc(UUID accountId);

    void deleteByAccountId(UUID accountId);
}
