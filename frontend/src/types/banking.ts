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

export type ComplianceCaseStatus = "OPEN" | "APPROVED" | "REJECTED";

export interface ComplianceCaseSummary {
  caseId: string;
  transferId: string;
  status: ComplianceCaseStatus;
  version: number;
  amountMinor: number;
  currency: string;
  sourceAccountNumber: string;
  recipientAccountNumber: string;
  senderEmail: string;
  riskScore: number;
  riskBand: RiskBand;
  inferenceEngine: string | null;
  createdAt: string;
  resolvedAt: string | null;
}

export interface LinkedEntitySummary {
  priorTransfersBetweenPair: number;
  distinctSendersToRecipient30d: number;
  senderTransfersLast24h: number;
  senderVolumeLast24hMinor: number;
}

export interface ComplianceCaseDetail {
  caseId: string;
  status: ComplianceCaseStatus;
  version: number;
  verdictRationale: string | null;
  assignedOfficerId: string | null;
  resolvedAt: string | null;
  transferId: string;
  transferStatus: TransferStatus;
  amountMinor: number;
  currency: string;
  category: string;
  description: string;
  sourceAccountNumber: string;
  recipientAccountNumber: string;
  senderEmail: string;
  senderName: string;
  journalEntryId: string | null;
  riskScore: number;
  riskBand: RiskBand;
  inferenceEngine: string;
  inferenceLatencyMicros: number;
  modelVersion: string;
  ruleVersion: number;
  reasonCodes: ReasonContribution[];
  featureSnapshot: Record<string, number>;
  linkedEntities: LinkedEntitySummary;
  createdAt: string;
}

export interface InspectorLedgerLeg {
  lineId: string;
  accountId: string;
  accountNumber: string;
  accountCategory: AccountCategory | null;
  direction: LedgerDirection;
  amountMinor: number;
  currency: string;
  balanceAfterMinor: number;
}

export interface InspectorAuditEntry {
  id: string;
  actionType: string;
  actorRole: string | null;
  correlationId: string;
  afterState: Record<string, unknown> | null;
  createdAt: string;
}

export interface InspectorJournalEntry {
  journalEntryId: string;
  referenceType: string;
  referenceId: string | null;
  description: string;
  reversesEntryId: string | null;
  transferId: string | null;
  transferStatus: TransferStatus | null;
  createdAt: string;
  legs: InspectorLedgerLeg[];
  auditTrail: InspectorAuditEntry[];
}

export interface ReconciliationRun {
  id: string;
  triggeredBy: string;
  status: "HEALTHY" | "DISCREPANCY_DETECTED";
  journalEntriesChecked: number;
  unbalancedJournalsCount: number;
  currencyImbalanceCount: number;
  accountBalanceMismatches: number;
  details: Record<string, string>;
  executedAt: string;
}

export interface RiskSummaryResponse {
  onnxHealthy: boolean;
  modelVersion: string;
  activeRule: {
    ruleVersion: number;
    mediumThreshold: number;
    highThreshold: number;
  };
  psi: {
    status: string;
    psiValue: number;
    sampleSize: number;
  };
}

export interface HistoricalBalancePoint {
  date: string;
  balanceMinor: number;
}

export interface ForecastPoint {
  date: string;
  projectedBalanceMinor: number;
  lowerBoundMinor: number;
  upperBoundMinor: number;
}

export interface RecurringBillDto {
  id: string;
  merchantLabel: string;
  category: string;
  expectedAmountMinor: number;
  intervalDays: number;
  nextDueDate: string;
  confidence: number;
}

export interface SpendAnomalyDto {
  id: string;
  ledgerLineId: string;
  category: string;
  amountMinor: number;
  baselineMedianMinor: number;
  modifiedZScore: number;
  severity: "MODERATE" | "HIGH";
  explanation: string;
  occurredAt: string;
}

export interface AccountAnalyticsResponse {
  accountId: string;
  accountNumber: string;
  currency: string;
  computedAt: string;
  historicalSeries: HistoricalBalancePoint[];
  forecastSeries: ForecastPoint[];
  recurringBills: RecurringBillDto[];
  anomalies: SpendAnomalyDto[];
}

export interface StatementLineDto {
  lineId: string;
  journalEntryId: string;
  referenceType: string;
  description: string;
  direction: LedgerDirection;
  amountMinor: number;
  balanceAfterMinor: number;
  createdAt: string;
}

export interface MonthlyStatementResponse {
  accountId: string;
  accountNumber: string;
  currency: string;
  year: number;
  month: number;
  openingBalanceMinor: number;
  closingBalanceMinor: number;
  totalCreditsMinor: number;
  totalDebitsMinor: number;
  lines: StatementLineDto[];
}

export interface SettlementLegDto {
  lineId: string;
  accountNumber: string;
  accountCategory: AccountCategory | null;
  direction: LedgerDirection;
  amountMinor: number;
  currency: string;
  balanceAfterMinor: number;
}

export interface SettlementDrawerResponse {
  journalEntryId: string;
  referenceType: string;
  referenceId: string | null;
  description: string;
  reversesEntryId: string | null;
  createdAt: string;
  legs: SettlementLegDto[];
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
