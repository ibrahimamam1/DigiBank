-- DigiBank V7: Seed system-level internal accounts for XAF (Central African CFA franc)
INSERT INTO accounts (
    id, owner_user_id, account_number, account_category, account_type, currency, status,
    posted_balance_minor, pending_holds_minor, available_balance_minor
) VALUES
    ('00000000-0000-0000-0000-000000000011', NULL, 'SYS-EXT-CLR-XAF', 'INTERNAL', 'EXTERNAL_CLEARING_ASSET', 'XAF', 'ACTIVE', 0, 0, 0),
    ('00000000-0000-0000-0000-000000000012', NULL, 'SYS-FEE-REV-XAF', 'INTERNAL', 'FEE_REVENUE_INCOME', 'XAF', 'ACTIVE', 0, 0, 0),
    ('00000000-0000-0000-0000-000000000013', NULL, 'SYS-STL-SUS-XAF', 'INTERNAL', 'SETTLEMENT_SUSPENSE', 'XAF', 'ACTIVE', 0, 0, 0)
ON CONFLICT DO NOTHING;
