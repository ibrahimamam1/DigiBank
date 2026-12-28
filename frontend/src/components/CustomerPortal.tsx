import { Fragment, useEffect, useState, type FormEvent } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import {
  CreditCard,
  Plus,
  ArrowDownLeft,
  ArrowUpRight,
  Snowflake,
  Globe,
  ShoppingBag,
  History,
  ShieldAlert,
  FileDown,
  ChevronDown,
  ChevronRight,
  AlertTriangle,
  MoreVertical,
  Trash2,
} from "lucide-react";
import { apiFetch, ApiClientError } from "../lib/api";
import { formatMinorUnits, parseToMinorUnits } from "../lib/money";
import { downloadMonthlyStatementPdf } from "../lib/pdfStatement";
import type {
  AccountAnalyticsResponse,
  AccountSummary,
  AccountType,
  CardStatus,
  CashMovementResponse,
  LedgerLineItem,
  LedgerPage,
  MonthlyStatementResponse,
  SettlementDrawerResponse,
  VirtualCard,
} from "../types/banking";
import { TransferAndSchedulePanel } from "./TransferAndSchedulePanel";
import { SpendAnalyticsPanel } from "./SpendAnalyticsPanel";

export function CustomerPortal() {
  const queryClient = useQueryClient();

  const [selectedAccountId, setSelectedAccountId] = useState<string | null>(null);
  const [cashMode, setCashMode] = useState<"DEPOSIT" | "WITHDRAWAL">("DEPOSIT");
  const [cashAmount, setCashAmount] = useState("250.00");
  const [cashDescription, setCashDescription] = useState("");
  const [idempotencyKey, setIdempotencyKey] = useState(() => crypto.randomUUID());
  const [cashFeedback, setCashFeedback] = useState<string | null>(null);

  const [ledgerCursorStack, setLedgerCursorStack] = useState<string[]>([]);
  const [olderLines, setOlderLines] = useState<LedgerLineItem[]>([]);
  const [expandedJournalId, setExpandedJournalId] = useState<string | null>(null);
  const [drawerData, setDrawerData] = useState<Record<string, SettlementDrawerResponse>>({});
  const [downloadingPdf, setDownloadingPdf] = useState(false);
  const [openMenuAccountId, setOpenMenuAccountId] = useState<string | null>(null);
  const [accountToDelete, setAccountToDelete] = useState<AccountSummary | null>(null);
  const [deleteError, setDeleteError] = useState<string | null>(null);

  useEffect(() => {
    if (!openMenuAccountId) {
      return;
    }
    function handleCloseMenu(event: MouseEvent) {
      const target = event.target as HTMLElement | null;
      if (!target?.closest("[data-account-menu]")) {
        setOpenMenuAccountId(null);
      }
    }
    function handleKeyDown(event: KeyboardEvent) {
      if (event.key === "Escape") {
        setOpenMenuAccountId(null);
      }
    }
    document.addEventListener("mousedown", handleCloseMenu);
    document.addEventListener("keydown", handleKeyDown);
    return () => {
      document.removeEventListener("mousedown", handleCloseMenu);
      document.removeEventListener("keydown", handleKeyDown);
    };
  }, [openMenuAccountId]);

  const accountsQuery = useQuery({
    queryKey: ["accounts"],
    queryFn: () => apiFetch<AccountSummary[]>("/api/v1/accounts"),
  });

  const cardsQuery = useQuery({
    queryKey: ["cards"],
    queryFn: () => apiFetch<VirtualCard[]>("/api/v1/cards"),
  });

  const accounts = accountsQuery.data ?? [];
  const activeAccount =
    accounts.find((a) => a.id === selectedAccountId) ?? accounts[0] ?? null;

  const ledgerQuery = useQuery({
    queryKey: ["ledger", activeAccount?.id],
    queryFn: () => apiFetch<LedgerPage>(`/api/v1/accounts/${activeAccount!.id}/ledger?limit=15`),
    enabled: Boolean(activeAccount?.id),
  });

  const analyticsQuery = useQuery({
    queryKey: ["analytics", activeAccount?.id],
    queryFn: () => apiFetch<AccountAnalyticsResponse>(`/api/v1/analytics/accounts/${activeAccount!.id}`),
    enabled: Boolean(activeAccount?.id),
  });

  const anomalyByLineId = new Map(
    (analyticsQuery.data?.anomalies ?? []).map((a) => [a.ledgerLineId, a])
  );

  async function toggleSettlementDrawer(journalEntryId: string) {
    if (!activeAccount) {
      return;
    }
    if (expandedJournalId === journalEntryId) {
      setExpandedJournalId(null);
      return;
    }
    setExpandedJournalId(journalEntryId);
    if (!drawerData[journalEntryId]) {
      const detail = await apiFetch<SettlementDrawerResponse>(
        `/api/v1/accounts/${activeAccount.id}/ledger/${journalEntryId}/legs`
      );
      setDrawerData((prev) => ({ ...prev, [journalEntryId]: detail }));
    }
  }

  async function handleDownloadMonthlyPdf() {
    if (!activeAccount) {
      return;
    }
    setDownloadingPdf(true);
    try {
      const now = new Date();
      const stmt = await apiFetch<MonthlyStatementResponse>(
        `/api/v1/accounts/${activeAccount.id}/statement?year=${now.getUTCFullYear()}&month=${now.getUTCMonth() + 1}`
      );
      downloadMonthlyStatementPdf(stmt);
    } finally {
      setDownloadingPdf(false);
    }
  }

  const openAccountMutation = useMutation({
    mutationFn: (accountType: AccountType) =>
      apiFetch<AccountSummary>("/api/v1/accounts", {
        method: "POST",
        body: JSON.stringify({ accountType, currency: "USD" }),
      }),
    onSuccess: (created) => {
      setSelectedAccountId(created.id);
      void queryClient.invalidateQueries({ queryKey: ["accounts"] });
    },
  });

  const deleteAccountMutation = useMutation({
    mutationFn: (accountId: string) =>
      apiFetch<void>(`/api/v1/accounts/${accountId}`, {
        method: "DELETE",
      }),
    onSuccess: (_data, deletedAccountId) => {
      setAccountToDelete(null);
      setDeleteError(null);
      if (selectedAccountId === deletedAccountId || activeAccount?.id === deletedAccountId) {
        setSelectedAccountId(null);
        setOlderLines([]);
        setLedgerCursorStack([]);
        setExpandedJournalId(null);
        setCashFeedback(null);
      }
      void queryClient.invalidateQueries({ queryKey: ["accounts"] });
      void queryClient.invalidateQueries({ queryKey: ["cards"] });
    },
    onError: (err) => {
      if (err instanceof ApiClientError) {
        setDeleteError(err.message);
      } else {
        setDeleteError((err as Error).message || "Failed to delete account.");
      }
    },
  });

  const cashMutation = useMutation({
    mutationFn: async () => {
      if (!activeAccount) {
        throw new Error("Select an account first");
      }
      const amountMinor = parseToMinorUnits(cashAmount, activeAccount.currency);
      if (amountMinor === null) {
        throw new Error("Enter a valid positive amount (max 2 decimals)");
      }
      const path = cashMode === "DEPOSIT" ? "/api/v1/deposits" : "/api/v1/withdrawals";
      return apiFetch<CashMovementResponse>(path, {
        method: "POST",
        headers: { "Idempotency-Key": idempotencyKey },
        body: JSON.stringify({
          accountId: activeAccount.id,
          amountMinor,
          currency: activeAccount.currency,
          description: cashDescription.trim() || undefined,
        }),
      });
    },
    onSuccess: (res) => {
      setCashFeedback(
        `${res.referenceType} posted (${formatMinorUnits(res.amountMinor, res.currency)}). Journal ${res.journalEntryId.slice(0, 8)}...`
      );
      setIdempotencyKey(crypto.randomUUID());
      setCashDescription("");
      setOlderLines([]);
      setLedgerCursorStack([]);
      void queryClient.invalidateQueries({ queryKey: ["accounts"] });
      void queryClient.invalidateQueries({ queryKey: ["ledger", activeAccount?.id] });
    },
    onError: (err) => {
      if (err instanceof ApiClientError) {
        setCashFeedback(`Error (${err.status}): ${err.message}`);
      } else {
        setCashFeedback((err as Error).message);
      }
    },
  });

  const issueCardMutation = useMutation({
    mutationFn: (accountId: string) =>
      apiFetch<VirtualCard>("/api/v1/cards", {
        method: "POST",
        body: JSON.stringify({ accountId, dailyLimitMinor: 250_000 }),
      }),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ["cards"] });
    },
  });

  const updateCardMutation = useMutation({
    mutationFn: (payload: {
      cardId: string;
      version: number;
      status: CardStatus;
      dailyLimitMinor: number;
      onlineEnabled: boolean;
      internationalEnabled: boolean;
    }) =>
      apiFetch<VirtualCard>(`/api/v1/cards/${payload.cardId}`, {
        method: "PATCH",
        body: JSON.stringify({
          version: payload.version,
          status: payload.status,
          dailyLimitMinor: payload.dailyLimitMinor,
          onlineEnabled: payload.onlineEnabled,
          internationalEnabled: payload.internationalEnabled,
        }),
      }),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ["cards"] });
    },
  });

  function handleCashSubmit(event: FormEvent) {
    event.preventDefault();
    setCashFeedback(null);
    cashMutation.mutate();
  }

  async function loadMoreLedger() {
    if (!activeAccount) {
      return;
    }
    const cursor = ledgerCursorStack.at(-1) ?? ledgerQuery.data?.nextCursor;
    if (!cursor) {
      return;
    }
    const page = await apiFetch<LedgerPage>(
      `/api/v1/accounts/${activeAccount.id}/ledger?cursor=${encodeURIComponent(cursor)}&limit=15`
    );
    setOlderLines((prev) => [...prev, ...page.items]);
    if (page.nextCursor) {
      setLedgerCursorStack((prev) => [...prev, page.nextCursor!]);
    } else {
      setLedgerCursorStack([]);
    }
  }

  const displayedLedgerLines = [...(ledgerQuery.data?.items ?? []), ...olderLines];
  const hasMoreLedger =
    olderLines.length > 0 ? ledgerCursorStack.length > 0 : Boolean(ledgerQuery.data?.hasMore);

  return (
    <div className="space-y-8">
      {/* Accounts Overview */}
      <section className="space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h2 className="text-lg font-semibold text-white">Accounts &amp; Ledger Balances</h2>
          </div>
          <div className="flex items-center gap-2">
            <button
              type="button"
              disabled={openAccountMutation.isPending}
              onClick={() => openAccountMutation.mutate("CHECKING")}
              className="inline-flex items-center gap-1.5 rounded-lg bg-emerald-500 hover:bg-emerald-400 px-3 py-1.5 text-xs font-semibold text-slate-950 transition"
            >
              <Plus className="h-3.5 w-3.5" />
              Open Checking
            </button>
            <button
              type="button"
              disabled={openAccountMutation.isPending}
              onClick={() => openAccountMutation.mutate("SAVINGS")}
              className="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 hover:border-slate-500 px-3 py-1.5 text-xs font-semibold text-slate-200 transition"
            >
              <Plus className="h-3.5 w-3.5" />
              Open Savings
            </button>
          </div>
        </div>

        {accountsQuery.isLoading ? (
          <div className="rounded-xl border border-slate-800 bg-slate-900/50 p-6 text-sm text-slate-400">
            Loading accounts...
          </div>
        ) : accounts.length === 0 ? (
          <div className="rounded-xl border border-dashed border-slate-700 bg-slate-900/40 p-8 text-center">
            <p className="text-sm text-slate-300 mb-3">
              No bank accounts yet. Open a Checking or Savings account to begin.
            </p>
            <button
              type="button"
              onClick={() => openAccountMutation.mutate("CHECKING")}
              className="rounded-lg bg-emerald-500 hover:bg-emerald-400 px-4 py-2 text-xs font-semibold text-slate-950"
            >
              Open Starter USD Checking
            </button>
          </div>
        ) : (
          <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-4">
            {accounts.map((acc) => {
              const selected = activeAccount?.id === acc.id;
              const menuOpen = openMenuAccountId === acc.id;
              return (
                <div
                  key={acc.id}
                  role="button"
                  tabIndex={0}
                  onClick={() => {
                    setSelectedAccountId(acc.id);
                    setOlderLines([]);
                    setLedgerCursorStack([]);
                  }}
                  onKeyDown={(e) => {
                    if (e.key === "Enter" || e.key === " ") {
                      e.preventDefault();
                      setSelectedAccountId(acc.id);
                      setOlderLines([]);
                      setLedgerCursorStack([]);
                    }
                  }}
                  className={`relative text-left rounded-2xl border p-5 transition cursor-pointer ${
                    selected
                      ? "border-emerald-500/70 bg-slate-900 shadow-lg shadow-emerald-500/5"
                      : "border-slate-800 bg-slate-900/60 hover:border-slate-700"
                  }`}
                >
                  <div className="flex items-center justify-between mb-3 gap-2">
                    <span className="text-xs font-semibold uppercase tracking-wider text-emerald-400">
                      {acc.accountType}
                    </span>
                    <div className="flex items-center gap-1.5">
                      <span className="text-[11px] font-mono text-slate-400">{acc.accountNumber}</span>
                      {(acc.accountType === "CHECKING" || acc.accountType === "SAVINGS") && (
                        <div className="relative" data-account-menu>
                          <button
                            type="button"
                            aria-label={`Account actions for ${acc.accountNumber}`}
                            aria-haspopup="menu"
                            aria-expanded={menuOpen}
                            onClick={(e) => {
                              e.stopPropagation();
                              setOpenMenuAccountId((prev) => (prev === acc.id ? null : acc.id));
                            }}
                            className="rounded-md p-1 text-slate-400 hover:text-white hover:bg-slate-800 transition"
                          >
                            <MoreVertical className="h-4 w-4" />
                          </button>
                          {menuOpen && (
                            <div
                              role="menu"
                              onClick={(e) => e.stopPropagation()}
                              className="absolute right-0 top-7 z-20 w-36 rounded-lg border border-slate-700 bg-slate-900 py-1 shadow-xl"
                            >
                              <button
                                type="button"
                                role="menuitem"
                                onClick={() => {
                                  setOpenMenuAccountId(null);
                                  setDeleteError(null);
                                  setAccountToDelete(acc);
                                }}
                                className="flex w-full items-center gap-2 px-3 py-1.5 text-left text-xs font-medium text-rose-400 hover:bg-rose-500/10 hover:text-rose-300 transition"
                              >
                                <Trash2 className="h-3.5 w-3.5" />
                                Delete
                              </button>
                            </div>
                          )}
                        </div>
                      )}
                    </div>
                  </div>
                  <div className="text-2xl font-bold text-white tabular-nums">
                    {formatMinorUnits(acc.availableBalanceMinor, acc.currency)}
                  </div>
                  <div className="text-[11px] text-slate-400 mb-4">Available Balance ({acc.currency})</div>
                  <div className="grid grid-cols-2 gap-2 pt-3 border-t border-slate-800 text-xs">
                    <div>
                      <span className="text-slate-500 block">Posted</span>
                      <span className="text-slate-200 font-medium tabular-nums">
                        {formatMinorUnits(acc.postedBalanceMinor, acc.currency)}
                      </span>
                    </div>
                    <div>
                      <span className="text-slate-500 block">Pending Holds</span>
                      <span className="text-amber-300 font-medium tabular-nums">
                        {formatMinorUnits(acc.pendingHoldsMinor, acc.currency)}
                      </span>
                    </div>
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </section>

      {activeAccount && (
        <div className="grid grid-cols-1 lg:grid-cols-12 gap-6">
          {/* Cash Deposit / Withdrawal with Idempotency-Key */}
          <section className="lg:col-span-5 rounded-2xl border border-slate-800 bg-slate-900/70 p-6 space-y-4">
            <div className="flex items-center justify-between">
              <h3 className="text-base font-semibold text-white">External Clearing Deposit / Withdrawal</h3>
              <span className="text-[11px] font-mono text-slate-500">
                Key: {idempotencyKey.slice(0, 8)}
              </span>
            </div>

            <div className="grid grid-cols-2 gap-2 p-1 rounded-xl bg-slate-950 border border-slate-800">
              <button
                type="button"
                onClick={() => {
                  setCashMode("DEPOSIT");
                  setIdempotencyKey(crypto.randomUUID());
                  setCashFeedback(null);
                }}
                className={`py-1.5 text-xs font-semibold rounded-lg flex items-center justify-center gap-1.5 ${
                  cashMode === "DEPOSIT" ? "bg-emerald-500 text-slate-950" : "text-slate-400 hover:text-white"
                }`}
              >
                <ArrowDownLeft className="h-3.5 w-3.5" />
                Deposit
              </button>
              <button
                type="button"
                onClick={() => {
                  setCashMode("WITHDRAWAL");
                  setIdempotencyKey(crypto.randomUUID());
                  setCashFeedback(null);
                }}
                className={`py-1.5 text-xs font-semibold rounded-lg flex items-center justify-center gap-1.5 ${
                  cashMode === "WITHDRAWAL" ? "bg-amber-400 text-slate-950" : "text-slate-400 hover:text-white"
                }`}
              >
                <ArrowUpRight className="h-3.5 w-3.5" />
                Withdraw
              </button>
            </div>

            <form onSubmit={handleCashSubmit} className="space-y-3">
              <div>
                <label className="block text-xs text-slate-400 mb-1">
                  Amount ({activeAccount.currency})
                </label>
                <input
                  type="text"
                  inputMode="decimal"
                  required
                  value={cashAmount}
                  onChange={(e) => {
                    setCashAmount(e.target.value);
                    setIdempotencyKey(crypto.randomUUID());
                  }}
                  className="w-full rounded-lg bg-slate-950 border border-slate-800 px-3 py-2 text-sm text-white focus:outline-none focus:border-emerald-500"
                />
              </div>
              <div>
                <label className="block text-xs text-slate-400 mb-1">Memo (optional)</label>
                <input
                  type="text"
                  maxLength={200}
                  value={cashDescription}
                  onChange={(e) => {
                    setCashDescription(e.target.value);
                    setIdempotencyKey(crypto.randomUUID());
                  }}
                  placeholder={cashMode === "DEPOSIT" ? "Payroll ACH funding" : "External bank pull"}
                  className="w-full rounded-lg bg-slate-950 border border-slate-800 px-3 py-2 text-sm text-white focus:outline-none focus:border-emerald-500"
                />
              </div>

              {cashFeedback && (
                <div className="rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-xs text-slate-200">
                  {cashFeedback}
                </div>
              )}

              <button
                type="submit"
                disabled={cashMutation.isPending}
                className="w-full rounded-lg bg-emerald-500 hover:bg-emerald-400 disabled:opacity-50 py-2 text-xs font-semibold text-slate-950 transition"
              >
                {cashMutation.isPending
                  ? "Posting Double-Entry Ledger..."
                  : cashMode === "DEPOSIT"
                    ? `Post Deposit to ${activeAccount.accountNumber}`
                    : `Post Withdrawal from ${activeAccount.accountNumber}`}
              </button>
            </form>
          </section>

          {/* Virtual Debit Cards Panel */}
          <section className="lg:col-span-7 rounded-2xl border border-slate-800 bg-slate-900/70 p-6 space-y-4">
            <div className="flex items-center justify-between">
              <div className="flex items-center gap-2">
                <CreditCard className="h-4 w-4 text-emerald-400" />
                <h3 className="text-base font-semibold text-white">Virtual Debit Cards</h3>
              </div>
              {activeAccount.accountType === "CHECKING" && (
                <button
                  type="button"
                  disabled={issueCardMutation.isPending}
                  onClick={() => issueCardMutation.mutate(activeAccount.id)}
                  className="inline-flex items-center gap-1 rounded-lg border border-emerald-500/40 bg-emerald-500/10 hover:bg-emerald-500/20 px-3 py-1.5 text-xs font-semibold text-emerald-300"
                >
                  <Plus className="h-3.5 w-3.5" />
                  Issue Virtual Card
                </button>
              )}
            </div>

            {updateCardMutation.isError && (
              <div className="flex items-center gap-2 rounded-lg border border-rose-500/30 bg-rose-500/10 px-3 py-2 text-xs text-rose-300">
                <ShieldAlert className="h-4 w-4 shrink-0" />
                {(updateCardMutation.error as Error).message}
              </div>
            )}

            {(cardsQuery.data ?? []).length === 0 ? (
              <p className="text-xs text-slate-400 py-6 text-center border border-dashed border-slate-800 rounded-xl">
                No virtual cards issued yet. Select a Checking account and click &ldquo;Issue Virtual Card&rdquo;.
              </p>
            ) : (
              <div className="space-y-4">
                {(cardsQuery.data ?? []).map((card) => {
                  const isFrozen = card.status === "FROZEN";
                  return (
                    <div
                      key={card.id}
                      className="rounded-xl border border-slate-800 bg-slate-950/80 p-4 space-y-4"
                    >
                      <div className="flex flex-wrap items-center justify-between gap-2">
                        <div>
                          <div className="font-mono text-sm font-semibold text-white">{card.maskedPan}</div>
                          <div className="text-[11px] text-slate-400">
                            Exp {String(card.expiryMonth).padStart(2, "0")}/{card.expiryYear} · v{card.version}
                          </div>
                        </div>
                        <button
                          type="button"
                          disabled={updateCardMutation.isPending}
                          onClick={() =>
                            updateCardMutation.mutate({
                              cardId: card.id,
                              version: card.version,
                              status: isFrozen ? "ACTIVE" : "FROZEN",
                              dailyLimitMinor: card.dailyLimitMinor,
                              onlineEnabled: card.onlineEnabled,
                              internationalEnabled: card.internationalEnabled,
                            })
                          }
                          className={`inline-flex items-center gap-1.5 rounded-lg px-3 py-1.5 text-xs font-semibold transition ${
                            isFrozen
                              ? "bg-sky-500/20 text-sky-300 border border-sky-500/40"
                              : "bg-emerald-500/15 text-emerald-300 border border-emerald-500/30"
                          }`}
                        >
                          <Snowflake className="h-3.5 w-3.5" />
                          {isFrozen ? "Frozen (Click to Unfreeze)" : "Active (Freeze Card)"}
                        </button>
                      </div>

                      <div className="space-y-1.5">
                        <div className="flex justify-between text-xs">
                          <span className="text-slate-400">Daily Spend Cap</span>
                          <span className="text-white font-semibold tabular-nums">
                            {formatMinorUnits(card.dailyLimitMinor, "USD")}
                          </span>
                        </div>
                        <input
                          type="range"
                          min={10_000}
                          max={1_000_000}
                          step={10_000}
                          value={card.dailyLimitMinor}
                          onChange={(e) =>
                            updateCardMutation.mutate({
                              cardId: card.id,
                              version: card.version,
                              status: card.status,
                              dailyLimitMinor: Number(e.target.value),
                              onlineEnabled: card.onlineEnabled,
                              internationalEnabled: card.internationalEnabled,
                            })
                          }
                          className="w-full accent-emerald-500"
                        />
                      </div>

                      <div className="flex flex-wrap gap-3 pt-1">
                        <button
                          type="button"
                          disabled={updateCardMutation.isPending}
                          onClick={() =>
                            updateCardMutation.mutate({
                              cardId: card.id,
                              version: card.version,
                              status: card.status,
                              dailyLimitMinor: card.dailyLimitMinor,
                              onlineEnabled: !card.onlineEnabled,
                              internationalEnabled: card.internationalEnabled,
                            })
                          }
                          className={`inline-flex items-center gap-1.5 rounded-lg border px-3 py-1.5 text-xs ${
                            card.onlineEnabled
                              ? "border-emerald-500/40 bg-emerald-500/10 text-emerald-300"
                              : "border-slate-700 bg-slate-900 text-slate-400"
                          }`}
                        >
                          <ShoppingBag className="h-3.5 w-3.5" />
                          Online: {card.onlineEnabled ? "ON" : "OFF"}
                        </button>

                        <button
                          type="button"
                          disabled={updateCardMutation.isPending}
                          onClick={() =>
                            updateCardMutation.mutate({
                              cardId: card.id,
                              version: card.version,
                              status: card.status,
                              dailyLimitMinor: card.dailyLimitMinor,
                              onlineEnabled: card.onlineEnabled,
                              internationalEnabled: !card.internationalEnabled,
                            })
                          }
                          className={`inline-flex items-center gap-1.5 rounded-lg border px-3 py-1.5 text-xs ${
                            card.internationalEnabled
                              ? "border-emerald-500/40 bg-emerald-500/10 text-emerald-300"
                              : "border-slate-700 bg-slate-900 text-slate-400"
                          }`}
                        >
                          <Globe className="h-3.5 w-3.5" />
                          International: {card.internationalEnabled ? "ON" : "OFF"}
                        </button>
                      </div>
                    </div>
                  );
                })}
              </div>
            )}
          </section>
        </div>
      )}

      {/* Spend Analytics & 30-Day Balance Forecast */}
      {activeAccount && <SpendAnalyticsPanel account={activeAccount} />}

      {/* Real-Time Risk-Scored Transfers & Recurring Schedules */}
      {activeAccount && (
        <TransferAndSchedulePanel accounts={accounts} activeAccount={activeAccount} />
      )}

      {/* Cursor-Paginated Double-Entry Transaction Ledger */}
      {activeAccount && (
        <section className="rounded-2xl border border-slate-800 bg-slate-900/70 p-6 space-y-4">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="flex items-center gap-2">
              <History className="h-4 w-4 text-emerald-400" />
              <h3 className="text-base font-semibold text-white">
                Immutable Double-Entry Ledger — {activeAccount.accountNumber}
              </h3>
            </div>
            <div className="flex items-center gap-3">
              <span className="text-xs text-slate-400">Click row for settlement drawer</span>
              <button
                type="button"
                disabled={downloadingPdf}
                onClick={() => void handleDownloadMonthlyPdf()}
                className="inline-flex items-center gap-1.5 rounded-lg border border-emerald-500/40 bg-emerald-500/10 hover:bg-emerald-500/20 px-3 py-1.5 text-xs font-semibold text-emerald-300"
              >
                <FileDown className="h-3.5 w-3.5" />
                {downloadingPdf ? "Generating PDF..." : "Download Monthly PDF"}
              </button>
            </div>
          </div>

          {displayedLedgerLines.length === 0 ? (
            <p className="text-xs text-slate-400 py-6 text-center">
              No ledger postings yet for this account. Post a deposit above to inspect debit/credit legs.
            </p>
          ) : (
            <div className="overflow-x-auto">
              <table className="w-full text-left text-xs">
                <thead>
                  <tr className="border-b border-slate-800 text-slate-400">
                    <th className="py-2.5 pr-4">Timestamp</th>
                    <th className="py-2.5 pr-4">Type</th>
                    <th className="py-2.5 pr-4">Description</th>
                    <th className="py-2.5 pr-4">Direction</th>
                    <th className="py-2.5 pr-4 text-right">Amount</th>
                    <th className="py-2.5 text-right">Balance After</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-800/70">
                  {displayedLedgerLines.map((line) => {
                    const anomaly = anomalyByLineId.get(line.id);
                    const isOpen = expandedJournalId === line.journalEntryId;
                    const drawer = drawerData[line.journalEntryId];
                    return (
                      <Fragment key={line.id}>
                        <tr
                          onClick={() => void toggleSettlementDrawer(line.journalEntryId)}
                          className="hover:bg-slate-800/40 cursor-pointer"
                        >
                          <td className="py-2.5 pr-4 text-slate-400 whitespace-nowrap flex items-center gap-1.5">
                            {isOpen ? (
                              <ChevronDown className="h-3.5 w-3.5 text-emerald-400" />
                            ) : (
                              <ChevronRight className="h-3.5 w-3.5 text-slate-500" />
                            )}
                            {new Date(line.createdAt).toLocaleString()}
                          </td>
                          <td className="py-2.5 pr-4 font-mono text-slate-300">{line.referenceType}</td>
                          <td className="py-2.5 pr-4 text-slate-200">
                            <span>{line.description}</span>
                            {anomaly && (
                              <span
                                title={anomaly.explanation}
                                className="ml-2 inline-flex items-center gap-1 rounded-full bg-rose-500/15 border border-rose-500/40 px-2 py-0.5 text-[10px] font-semibold text-rose-300"
                              >
                                <AlertTriangle className="h-2.5 w-2.5" />
                                {anomaly.severity} · {anomaly.explanation}
                              </span>
                            )}
                          </td>
                          <td className="py-2.5 pr-4">
                            <span
                              className={`px-2 py-0.5 rounded-full font-semibold ${
                                line.direction === "CREDIT"
                                  ? "bg-emerald-500/15 text-emerald-300"
                                  : "bg-rose-500/15 text-rose-300"
                              }`}
                            >
                              {line.direction}
                            </span>
                          </td>
                          <td
                            className={`py-2.5 pr-4 text-right font-semibold tabular-nums ${
                              line.direction === "CREDIT" ? "text-emerald-300" : "text-rose-300"
                            }`}
                          >
                            {line.direction === "CREDIT" ? "+" : "-"}
                            {formatMinorUnits(line.amountMinor, line.currency)}
                          </td>
                          <td className="py-2.5 text-right font-medium text-white tabular-nums">
                            {formatMinorUnits(line.balanceAfterMinor, line.currency)}
                          </td>
                        </tr>
                        {isOpen && (
                          <tr className="bg-slate-950/90">
                            <td colSpan={6} className="p-4">
                              {!drawer ? (
                                <span className="text-xs text-slate-400">Loading settlement legs...</span>
                              ) : (
                                <div className="space-y-2">
                                  <div className="text-[11px] font-mono text-emerald-300">
                                    Journal {drawer.journalEntryId} · {drawer.referenceType}
                                    {drawer.reversesEntryId && ` · Reverses ${drawer.reversesEntryId}`}
                                  </div>
                                  <div className="grid grid-cols-1 sm:grid-cols-2 gap-2">
                                    {drawer.legs.map((leg) => (
                                      <div
                                        key={leg.lineId}
                                        className="flex items-center justify-between rounded-lg border border-slate-800 bg-slate-900 px-3 py-2 text-[11px]"
                                      >
                                        <div>
                                          <span className="font-mono text-white">{leg.accountNumber}</span>
                                          <span className="ml-2 text-slate-400">({leg.accountCategory})</span>
                                        </div>
                                        <span
                                          className={
                                            leg.direction === "CREDIT" ? "text-emerald-300" : "text-rose-300"
                                          }
                                        >
                                          {leg.direction} {formatMinorUnits(leg.amountMinor, leg.currency)}
                                        </span>
                                      </div>
                                    ))}
                                  </div>
                                </div>
                              )}
                            </td>
                          </tr>
                        )}
                      </Fragment>
                    );
                  })}
                </tbody>
              </table>
            </div>
          )}

          {hasMoreLedger && (
            <div className="pt-2 flex justify-center">
              <button
                type="button"
                onClick={() => void loadMoreLedger()}
                className="rounded-lg border border-slate-700 hover:border-slate-500 px-4 py-1.5 text-xs text-slate-200"
              >
                Load Older Entries
              </button>
            </div>
          )}
        </section>
      )}

      {accountToDelete && (
        <div
          className="fixed inset-0 z-50 flex items-center justify-center bg-slate-950/75 backdrop-blur-sm p-4"
          onClick={() => {
            if (!deleteAccountMutation.isPending) {
              setAccountToDelete(null);
              setDeleteError(null);
            }
          }}
        >
          <div
            role="dialog"
            aria-modal="true"
            aria-labelledby="delete-account-title"
            className="w-full max-w-md rounded-2xl border border-slate-700 bg-slate-900 p-6 shadow-2xl space-y-4"
            onClick={(e) => e.stopPropagation()}
          >
            <div className="flex items-start gap-3">
              <div className="rounded-lg bg-rose-500/15 p-2 text-rose-400">
                <Trash2 className="h-5 w-5" />
              </div>
              <div>
                <h3 id="delete-account-title" className="text-base font-semibold text-white">
                  Delete {accountToDelete.accountType === "CHECKING" ? "Checking" : "Savings"} Account
                </h3>
                <p className="text-xs text-slate-400 mt-1">
                  Account <span className="font-mono text-slate-200">{accountToDelete.accountNumber}</span> will be
                  closed and removed from your dashboard. Historical ledger entries remain archived for audit integrity.
                </p>
              </div>
            </div>

            {(accountToDelete.postedBalanceMinor !== 0 || accountToDelete.pendingHoldsMinor > 0) && (
              <div className="flex items-start gap-2 rounded-lg border border-amber-500/30 bg-amber-500/10 px-3 py-2 text-xs text-amber-200">
                <AlertTriangle className="h-4 w-4 shrink-0 mt-0.5 text-amber-400" />
                <span>
                  {accountToDelete.pendingHoldsMinor > 0
                    ? `This account has ${formatMinorUnits(accountToDelete.pendingHoldsMinor, accountToDelete.currency)} in pending holds. Wait for holds to settle before deleting.`
                    : `This account has a balance of ${formatMinorUnits(accountToDelete.postedBalanceMinor, accountToDelete.currency)}. Transfer or withdraw remaining funds before deleting.`}
                </span>
              </div>
            )}

            {deleteError && (
              <div className="flex items-start gap-2 rounded-lg border border-rose-500/30 bg-rose-500/10 px-3 py-2 text-xs text-rose-300">
                <ShieldAlert className="h-4 w-4 shrink-0 mt-0.5" />
                <span>{deleteError}</span>
              </div>
            )}

            <div className="flex items-center justify-end gap-2 pt-2">
              <button
                type="button"
                disabled={deleteAccountMutation.isPending}
                onClick={() => {
                  setAccountToDelete(null);
                  setDeleteError(null);
                }}
                className="rounded-lg border border-slate-700 hover:border-slate-500 px-3.5 py-1.5 text-xs font-medium text-slate-200 transition disabled:opacity-50"
              >
                Cancel
              </button>
              <button
                type="button"
                disabled={
                  deleteAccountMutation.isPending ||
                  accountToDelete.postedBalanceMinor !== 0 ||
                  accountToDelete.pendingHoldsMinor > 0
                }
                onClick={() => deleteAccountMutation.mutate(accountToDelete.id)}
                className="rounded-lg bg-rose-600 hover:bg-rose-500 px-3.5 py-1.5 text-xs font-semibold text-white transition disabled:opacity-50 disabled:cursor-not-allowed"
              >
                {deleteAccountMutation.isPending ? "Deleting..." : "Delete Account"}
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
