export type AccountCategory = "CUSTOMER" | "INTERNAL";
export type AccountType = "CHECKING" | "SAVINGS";
export type AccountStatus = "ACTIVE" | "FROZEN" | "CLOSED";
export type LedgerDirection = "DEBIT" | "CREDIT";
export type CardStatus = "ACTIVE" | "FROZEN" | "CANCELLED";
export type RiskBand = "LOW" | "MEDIUM" | "HIGH";
export type TransferStatus =
  | "POSTED"
  | "AWAITING_MFA"
  | "HELD_FOR_REVIEW"
  | "REJECTED"
  | "EXPIRED"
  | "REVERSED";
export type ScheduledTransferStatus = "ACTIVE" | "PAUSED" | "COMPLETED";

export interface ReasonContribution {
  feature: string;
  label: string;
  impact: number;
  value: number;
  baselineMean: number;
}

export interface TransferResponse {
  id: string;
  sourceAccountId: string;
  recipientAccountId: string;
  recipientAccountNumber: string;
  amountMinor: number;
  currency: string;
  category: string;
  description: string;
  status: TransferStatus;
  riskBand: RiskBand;
  riskScore: number;
  inferenceEngine: string | null;
  inferenceLatencyMicros: number;
  reasonCodes: ReasonContribution[];
  journalEntryId: string | null;
  holdId: string | null;
  mfaChallengeId: string | null;
  mfaExpiresAt: string | null;
  demoOtpCode: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface ScheduledTransfer {
  id: string;
  sourceAccountId: string;
  recipientAccountId: string;
  amountMinor: number;
  currency: string;
  category: string;
  description: string;
  recurrenceDays: number;
  nextRunAt: string;
  status: ScheduledTransferStatus;
  failureCount: number;
  lastError: string | null;
  version: number;
}

export interface DomainEventEnvelope {
  eventId: string;
  eventType: string;
  aggregateType: string;
  aggregateId: string;
  correlationId: string;
  occurredAt: string;
  payload: Record<string, unknown>;
}

export interface AccountSummary {
  id: string;
  accountNumber: string;
  accountCategory: AccountCategory;
  accountType: AccountType;
  currency: string;
  status: AccountStatus;
  postedBalanceMinor: number;
  pendingHoldsMinor: number;
  availableBalanceMinor: number;
  createdAt: string;
}

export interface CashMovementResponse {
  journalEntryId: string;
  accountId: string;
  referenceType: string;
  amountMinor: number;
  currency: string;
  postedBalanceMinor: number;
  pendingHoldsMinor: number;
  availableBalanceMinor: number;
  createdAt: string;
}

export interface LedgerLineItem {
  id: string;
  journalEntryId: string;
  referenceType: string;
  referenceId: string | null;
  description: string;
  direction: LedgerDirection;
  amountMinor: number;
  currency: string;
  balanceAfterMinor: number;
  createdAt: string;
}

export interface LedgerPage {
  items: LedgerLineItem[];
  nextCursor: string | null;
  hasMore: boolean;
}

export interface VirtualCard {
  id: string;
  accountId: string;
  maskedPan: string;
  expiryMonth: number;
  expiryYear: number;
  status: CardStatus;
  dailyLimitMinor: number;
  onlineEnabled: boolean;
  internationalEnabled: boolean;
  version: number;
  createdAt: string;
  updatedAt: string;
}
