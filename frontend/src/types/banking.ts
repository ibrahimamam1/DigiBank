export type AccountCategory = "CUSTOMER" | "INTERNAL";
export type AccountType = "CHECKING" | "SAVINGS";
export type AccountStatus = "ACTIVE" | "FROZEN" | "CLOSED";
export type LedgerDirection = "DEBIT" | "CREDIT";
export type CardStatus = "ACTIVE" | "FROZEN" | "CANCELLED";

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
