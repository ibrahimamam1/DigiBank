import { useState, type FormEvent } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Send, CalendarClock, Pause, Play, ShieldCheck, AlertTriangle } from "lucide-react";
import { apiFetch, ApiClientError } from "../lib/api";
import { formatMinorUnits, parseToMinorUnits } from "../lib/money";
import type { AccountSummary, ScheduledTransfer, TransferResponse } from "../types/banking";
import { StepUpMfaModal } from "./StepUpMfaModal";

interface TransferAndSchedulePanelProps {
  accounts: AccountSummary[];
  activeAccount: AccountSummary;
}

const CATEGORIES = ["TRANSFER", "RENT", "UTILITIES", "DINING", "GROCERIES", "SUBSCRIPTION"];

export function TransferAndSchedulePanel({ accounts, activeAccount }: TransferAndSchedulePanelProps) {
  const queryClient = useQueryClient();

  const [recipientNumber, setRecipientNumber] = useState("");
  const [amountInput, setAmountInput] = useState("75.00");
  const [category, setCategory] = useState("TRANSFER");
  const [description, setDescription] = useState("");
  const [deviceMismatch, setDeviceMismatch] = useState(false);
  const [idempotencyKey, setIdempotencyKey] = useState(() => crypto.randomUUID());
  const [transferFeedback, setTransferFeedback] = useState<string | null>(null);
  const [pendingMfaTransfer, setPendingMfaTransfer] = useState<TransferResponse | null>(null);

  const [schedRecipient, setSchedRecipient] = useState("");
  const [schedAmount, setSchedAmount] = useState("50.00");
  const [schedDays, setSchedDays] = useState(30);
  const [schedDesc, setSchedDesc] = useState("Monthly recurring payment");

  const transfersQuery = useQuery({
    queryKey: ["transfers"],
    queryFn: () => apiFetch<TransferResponse[]>("/api/v1/transfers?limit=20"),
  });

  const schedulesQuery = useQuery({
    queryKey: ["scheduled-transfers"],
    queryFn: () => apiFetch<ScheduledTransfer[]>("/api/v1/scheduled-transfers"),
  });

  const transferMutation = useMutation({
    mutationFn: async () => {
      const amountMinor = parseToMinorUnits(amountInput, activeAccount.currency);
      if (amountMinor === null) {
        throw new Error("Enter a valid positive amount (max 2 decimals)");
      }
      if (!recipientNumber.trim()) {
        throw new Error("Recipient account number is required");
      }
      return apiFetch<TransferResponse>("/api/v1/transfers", {
        method: "POST",
        headers: { "Idempotency-Key": idempotencyKey },
        body: JSON.stringify({
          sourceAccountId: activeAccount.id,
          recipientAccountNumber: recipientNumber.trim(),
          amountMinor,
          currency: activeAccount.currency,
          category,
          description: description.trim() || undefined,
          deviceIpMismatch: deviceMismatch,
          cardChannel: false,
          onlineChannel: false,
          internationalChannel: false,
        }),
      });
    },
    onSuccess: (res) => {
      setIdempotencyKey(crypto.randomUUID());
      setDescription("");
      void queryClient.invalidateQueries({ queryKey: ["accounts"] });
      void queryClient.invalidateQueries({ queryKey: ["ledger", activeAccount.id] });
      void queryClient.invalidateQueries({ queryKey: ["transfers"] });

      if (res.status === "AWAITING_MFA") {
        setPendingMfaTransfer(res);
        setTransferFeedback(
          `Step-up MFA triggered (${(res.riskScore * 100).toFixed(1)}% · ${res.riskBand}). Funds reserved.`
        );
      } else if (res.status === "HELD_FOR_REVIEW") {
        setTransferFeedback(
          `Transfer held for Compliance review (${(res.riskScore * 100).toFixed(1)}% · ${res.riskBand}).`
        );
      } else {
        setTransferFeedback(
          `Transfer POSTED in ${res.inferenceLatencyMicros} µs (${res.riskBand} risk ${(res.riskScore * 100).toFixed(1)}%).`
        );
      }
    },
    onError: (err) => {
      if (err instanceof ApiClientError) {
        setTransferFeedback(`Rejected (${err.status}): ${err.message}`);
        if (err.status === 422 || err.status === 400 || err.status === 404) {
          setIdempotencyKey(crypto.randomUUID());
        }
      } else {
        setTransferFeedback((err as Error).message);
      }
    },
  });

  const createScheduleMutation = useMutation({
    mutationFn: async () => {
      const amountMinor = parseToMinorUnits(schedAmount, activeAccount.currency);
      if (amountMinor === null) {
        throw new Error("Enter a valid positive schedule amount");
      }
      return apiFetch<ScheduledTransfer>("/api/v1/scheduled-transfers", {
        method: "POST",
        body: JSON.stringify({
          sourceAccountId: activeAccount.id,
          recipientAccountNumber: schedRecipient.trim(),
          amountMinor,
          currency: activeAccount.currency,
          category: "RENT",
          description: schedDesc.trim() || "Recurring payment",
          recurrenceDays: schedDays,
        }),
      });
    },
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ["scheduled-transfers"] });
    },
  });

  const toggleScheduleMutation = useMutation({
    mutationFn: (s: ScheduledTransfer) =>
      apiFetch<ScheduledTransfer>(`/api/v1/scheduled-transfers/${s.id}/status`, {
        method: "PATCH",
        body: JSON.stringify({
          version: s.version,
          status: s.status === "ACTIVE" ? "PAUSED" : "ACTIVE",
        }),
      }),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ["scheduled-transfers"] });
    },
  });

  function handleTransferSubmit(event: FormEvent) {
    event.preventDefault();
    setTransferFeedback(null);
    transferMutation.mutate();
  }

  function handleScheduleSubmit(event: FormEvent) {
    event.preventDefault();
    createScheduleMutation.mutate();
  }

  const otherOwnAccounts = accounts.filter((a) => a.id !== activeAccount.id);

  return (
    <div className="space-y-6">
      <div className="grid grid-cols-1 lg:grid-cols-12 gap-6">
        {/* Real-Time Risk-Scored Money Transfer */}
        <section className="lg:col-span-6 rounded-2xl border border-slate-800 bg-slate-900/70 p-6 space-y-4">
          <div className="flex items-center justify-between">
            <div className="flex items-center gap-2">
              <Send className="h-4 w-4 text-emerald-400" />
              <h3 className="text-base font-semibold text-white">Real-Time Transfer (ONNX Scored)</h3>
            </div>
            <span className="text-[11px] font-mono text-slate-500">Key: {idempotencyKey.slice(0, 8)}</span>
          </div>

          <form onSubmit={handleTransferSubmit} className="space-y-3">
            <div>
              <div className="flex items-center justify-between mb-1">
                <label className="text-xs text-slate-400">Recipient Account Number</label>
                {otherOwnAccounts.length > 0 && (
                  <button
                    type="button"
                    onClick={() => {
                      setRecipientNumber(otherOwnAccounts[0].accountNumber);
                      setIdempotencyKey(crypto.randomUUID());
                    }}
                    className="text-[11px] text-emerald-400 hover:underline"
                  >
                    Use {otherOwnAccounts[0].accountNumber}
                  </button>
                )}
              </div>
              <input
                type="text"
                required
                value={recipientNumber}
                onChange={(e) => {
                  setRecipientNumber(e.target.value);
                  setIdempotencyKey(crypto.randomUUID());
                }}
                placeholder="CHK-1234-5678"
                className="w-full rounded-lg bg-slate-950 border border-slate-800 px-3 py-2 text-sm font-mono text-white focus:outline-none focus:border-emerald-500"
              />
            </div>

            <div className="grid grid-cols-2 gap-3">
              <div>
                <label className="block text-xs text-slate-400 mb-1">
                  Amount ({activeAccount.currency})
                </label>
                <input
                  type="text"
                  inputMode="decimal"
                  required
                  value={amountInput}
                  onChange={(e) => {
                    setAmountInput(e.target.value);
                    setIdempotencyKey(crypto.randomUUID());
                  }}
                  className="w-full rounded-lg bg-slate-950 border border-slate-800 px-3 py-2 text-sm text-white focus:outline-none focus:border-emerald-500"
                />
              </div>
              <div>
                <label className="block text-xs text-slate-400 mb-1">Category</label>
                <select
                  value={category}
                  onChange={(e) => setCategory(e.target.value)}
                  className="w-full rounded-lg bg-slate-950 border border-slate-800 px-3 py-2 text-sm text-white focus:outline-none focus:border-emerald-500"
                >
                  {CATEGORIES.map((c) => (
                    <option key={c} value={c}>
                      {c}
                    </option>
                  ))}
                </select>
              </div>
            </div>

            <div>
              <label className="block text-xs text-slate-400 mb-1">Description</label>
              <input
                type="text"
                maxLength={200}
                value={description}
                onChange={(e) => setDescription(e.target.value)}
                placeholder="Invoice settlement / P2P payment"
                className="w-full rounded-lg bg-slate-950 border border-slate-800 px-3 py-2 text-sm text-white focus:outline-none focus:border-emerald-500"
              />
            </div>

            <label className="flex items-center gap-2 text-xs text-slate-300 cursor-pointer">
              <input
                type="checkbox"
                checked={deviceMismatch}
                onChange={(e) => {
                  setDeviceMismatch(e.target.checked);
                  setIdempotencyKey(crypto.randomUUID());
                }}
                className="accent-amber-400"
              />
              Simulate unrecognized device / IP mismatch (for MFA / Hold risk testing)
            </label>

            {transferMutation.isPending && (
              <div className="rounded-lg border border-sky-500/30 bg-sky-500/10 px-3 py-2 text-xs text-sky-300">
                Evaluating Redis velocity &amp; In-JVM ONNX fraud model — awaiting ledger settlement...
              </div>
            )}

            {transferFeedback && !transferMutation.isPending && (
              <div className="rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-xs text-slate-200 flex items-center gap-2">
                <ShieldCheck className="h-4 w-4 text-emerald-400 shrink-0" />
                <span>{transferFeedback}</span>
              </div>
            )}

            <button
              type="submit"
              disabled={transferMutation.isPending}
              className="w-full rounded-lg bg-emerald-500 hover:bg-emerald-400 disabled:opacity-50 py-2.5 text-xs font-semibold text-slate-950 transition"
            >
              {transferMutation.isPending
                ? "Scoring & Settling..."
                : `Send from ${activeAccount.accountNumber}`}
            </button>
          </form>
        </section>

        {/* Recurring Scheduled Transfers */}
        <section className="lg:col-span-6 rounded-2xl border border-slate-800 bg-slate-900/70 p-6 space-y-4">
          <div className="flex items-center gap-2">
            <CalendarClock className="h-4 w-4 text-emerald-400" />
            <h3 className="text-base font-semibold text-white">Recurring Scheduled Transfers</h3>
          </div>

          <form onSubmit={handleScheduleSubmit} className="grid grid-cols-1 sm:grid-cols-2 gap-3">
            <input
              type="text"
              required
              value={schedRecipient}
              onChange={(e) => setSchedRecipient(e.target.value)}
              placeholder="Recipient (CHK-...)"
              className="rounded-lg bg-slate-950 border border-slate-800 px-3 py-2 text-xs font-mono text-white"
            />
            <div className="flex gap-2">
              <input
                type="text"
                inputMode="decimal"
                required
                value={schedAmount}
                onChange={(e) => setSchedAmount(e.target.value)}
                placeholder="50.00"
                className="w-1/2 rounded-lg bg-slate-950 border border-slate-800 px-3 py-2 text-xs text-white"
              />
              <input
                type="number"
                min={1}
                max={365}
                value={schedDays}
                onChange={(e) => setSchedDays(Number(e.target.value))}
                className="w-1/2 rounded-lg bg-slate-950 border border-slate-800 px-3 py-2 text-xs text-white"
                title="Recurrence days"
              />
            </div>
            <input
              type="text"
              value={schedDesc}
              onChange={(e) => setSchedDesc(e.target.value)}
              placeholder="Schedule memo"
              className="sm:col-span-2 rounded-lg bg-slate-950 border border-slate-800 px-3 py-2 text-xs text-white"
            />
            <button
              type="submit"
              disabled={createScheduleMutation.isPending}
              className="sm:col-span-2 rounded-lg border border-emerald-500/40 bg-emerald-500/10 hover:bg-emerald-500/20 py-2 text-xs font-semibold text-emerald-300"
            >
              Create Every-{schedDays}-Day Schedule
            </button>
          </form>

          <div className="space-y-2 max-h-48 overflow-y-auto">
            {(schedulesQuery.data ?? []).map((s) => (
              <div
                key={s.id}
                className="flex items-center justify-between rounded-xl border border-slate-800 bg-slate-950 px-3 py-2 text-xs"
              >
                <div>
                  <div className="text-white font-medium">
                    {s.description} · {formatMinorUnits(s.amountMinor, s.currency)}
                  </div>
                  <div className="text-[11px] text-slate-400">
                    Every {s.recurrenceDays}d · Next: {new Date(s.nextRunAt).toLocaleDateString()} · {s.status}
                  </div>
                </div>
                <button
                  type="button"
                  onClick={() => toggleScheduleMutation.mutate(s)}
                  className="p-1.5 rounded-lg border border-slate-700 hover:border-slate-500 text-slate-300"
                  title={s.status === "ACTIVE" ? "Pause schedule" : "Resume schedule"}
                >
                  {s.status === "ACTIVE" ? <Pause className="h-3.5 w-3.5" /> : <Play className="h-3.5 w-3.5" />}
                </button>
              </div>
            ))}
          </div>
        </section>
      </div>

      {/* Recent Transfers & Risk Decision Audit */}
      <section className="rounded-2xl border border-slate-800 bg-slate-900/70 p-6 space-y-3">
        <h3 className="text-base font-semibold text-white">Recent Transfer Decisions &amp; Fraud Scoring</h3>
        {(transfersQuery.data ?? []).length === 0 ? (
          <p className="text-xs text-slate-400 py-4 text-center">No transfers initiated yet.</p>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-left text-xs">
              <thead>
                <tr className="border-b border-slate-800 text-slate-400">
                  <th className="py-2 pr-4">Time</th>
                  <th className="py-2 pr-4">Recipient</th>
                  <th className="py-2 pr-4">Category</th>
                  <th className="py-2 pr-4">Risk Score</th>
                  <th className="py-2 pr-4">Status</th>
                  <th className="py-2 text-right">Amount</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-800/70">
                {(transfersQuery.data ?? []).map((t) => (
                  <tr key={t.id} className="hover:bg-slate-800/30">
                    <td className="py-2 pr-4 text-slate-400 whitespace-nowrap">
                      {new Date(t.createdAt).toLocaleString()}
                    </td>
                    <td className="py-2 pr-4 font-mono text-slate-200">{t.recipientAccountNumber}</td>
                    <td className="py-2 pr-4 text-slate-300">{t.category}</td>
                    <td className="py-2 pr-4 tabular-nums">
                      <span
                        className={`px-2 py-0.5 rounded-full font-semibold ${
                          t.riskBand === "LOW"
                            ? "bg-emerald-500/15 text-emerald-300"
                            : t.riskBand === "MEDIUM"
                              ? "bg-amber-500/15 text-amber-300"
                              : "bg-rose-500/15 text-rose-300"
                        }`}
                      >
                        {(t.riskScore * 100).toFixed(1)}% · {t.riskBand}
                      </span>
                    </td>
                    <td className="py-2 pr-4">
                      {t.status === "AWAITING_MFA" ? (
                        <button
                          type="button"
                          onClick={() => setPendingMfaTransfer(t)}
                          className="inline-flex items-center gap-1 rounded-full bg-amber-400/20 border border-amber-400/40 px-2.5 py-0.5 text-amber-300 font-semibold hover:bg-amber-400/30"
                        >
                          <AlertTriangle className="h-3 w-3" />
                          Verify MFA
                        </button>
                      ) : (
                        <span className="font-mono text-slate-200">{t.status}</span>
                      )}
                    </td>
                    <td className="py-2 text-right font-semibold text-white tabular-nums">
                      {formatMinorUnits(t.amountMinor, t.currency)}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>

      {pendingMfaTransfer && (
        <StepUpMfaModal
          transfer={pendingMfaTransfer}
          onClose={() => setPendingMfaTransfer(null)}
          onVerified={(updated) => {
            setPendingMfaTransfer(null);
            setTransferFeedback(
              `Step-up MFA verified! Transfer ${updated.id.slice(0, 8)}... settled as POSTED.`
            );
          }}
        />
      )}
    </div>
  );
}
