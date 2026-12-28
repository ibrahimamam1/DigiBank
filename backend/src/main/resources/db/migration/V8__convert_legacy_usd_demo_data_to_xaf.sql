-- DigiBank V8: Convert legacy USD demo dataset to XAF so existing seeded accounts use XAF

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM accounts WHERE account_category = 'CUSTOMER' AND currency = 'USD'
    ) THEN
        RETURN;
    END IF;

    -- Remove unused XAF internal accounts seeded by V7 to free the (type, currency) slot
    DELETE FROM accounts
    WHERE account_category = 'INTERNAL'
      AND currency = 'XAF'
      AND posted_balance_minor = 0
      AND pending_holds_minor = 0
      AND NOT EXISTS (SELECT 1 FROM ledger_lines ll WHERE ll.account_id = accounts.id)
      AND NOT EXISTS (SELECT 1 FROM account_holds ah WHERE ah.account_id = accounts.id);

    -- Re-label USD internal accounts as XAF
    UPDATE accounts
    SET currency = 'XAF',
        account_number = replace(account_number, '-USD', '-XAF')
    WHERE account_category = 'INTERNAL' AND currency = 'USD';

    -- Re-label demo customer accounts
    UPDATE accounts
    SET currency = 'XAF'
    WHERE account_category = 'CUSTOMER' AND currency = 'USD';

    -- Re-label immutable ledger lines (triggers must be disabled for the data conversion)
    EXECUTE 'ALTER TABLE journal_entries DISABLE TRIGGER trg_journal_entries_immutable';
    EXECUTE 'ALTER TABLE ledger_lines DISABLE TRIGGER trg_ledger_lines_immutable';
    UPDATE ledger_lines SET currency = 'XAF' WHERE currency = 'USD';
    EXECUTE 'ALTER TABLE ledger_lines ENABLE TRIGGER trg_ledger_lines_immutable';
    EXECUTE 'ALTER TABLE journal_entries ENABLE TRIGGER trg_journal_entries_immutable';

    UPDATE transfers SET currency = 'XAF' WHERE currency = 'USD';
    UPDATE scheduled_transfers SET currency = 'XAF' WHERE currency = 'USD';
    UPDATE account_holds SET currency = 'XAF' WHERE currency = 'USD';
END $$;
