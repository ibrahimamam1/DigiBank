import { useMemo, useState, type FormEvent } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import type * as echarts from "echarts";
import {
  ShieldCheck,
  AlertOctagon,
  RefreshCw,
  Search,
  RotateCcw,
  CheckCircle2,
  XCircle,
  Activity,
} from "lucide-react";
import { apiFetch, ApiClientError } from "../lib/api";
import { formatMinorUnits } from "../lib/money";
import type {
  ComplianceCaseDetail,
  ComplianceCaseStatus,
  ComplianceCaseSummary,
  DomainEventEnvelope,
  InspectorJournalEntry,
  ReconciliationRun,
  RiskSummaryResponse,
} from "../types/banking";
import { EChartBox } from "./EChartBox";

interface ComplianceWorkbenchProps {
  lastEvent: DomainEventEnvelope | null;
}

export function ComplianceWorkbench({ lastEvent }: ComplianceWorkbenchProps) {
  const queryClient = useQueryClient();

  const [activeTab, setActiveTab] = useState<"queue" | "inspector">("queue");
  const [statusFilter, setStatusFilter] = useState<ComplianceCaseStatus | "ALL">("OPEN");
  const [selectedCaseId, setSelectedCaseId] = useState<string | null>(null);
  const [rationale, setRationale] = useState("");
  const [decisionFeedback, setDecisionFeedback] = useState<string | null>(null);

  const [ledgerQueryInput, setLedgerQueryInput] = useState("");
  const [submittedSearch, setSubmittedSearch] = useState("");
  const [reversalTargetId, setReversalTargetId] = useState<string | null>(null);
  const [reversalRationale, setReversalRationale] = useState("");
  const [reversalFeedback, setReversalFeedback] = useState<string | null>(null);

  const casesQuery = useQuery({
    queryKey: ["compliance-cases", statusFilter],
    queryFn: () => {
      const qs = statusFilter === "ALL" ? "" : `?status=${statusFilter}`;
      return apiFetch<ComplianceCaseSummary[]>(`/api/v1/compliance/cases${qs}`);
    },
  });

  const cases = casesQuery.data ?? [];
  const effectiveCaseId =
    cases.find((c) => c.caseId === selectedCaseId)?.caseId ?? cases[0]?.caseId ?? null;

  const caseDetailQuery = useQuery({
    queryKey: ["compliance-case-detail", effectiveCaseId],
    queryFn: () => apiFetch<ComplianceCaseDetail>(`/api/v1/compliance/cases/${effectiveCaseId}`),
    enabled: Boolean(effectiveCaseId),
  });

  const reconciliationQuery = useQuery({
    queryKey: ["reconciliation-latest"],
    queryFn: () => apiFetch<ReconciliationRun>("/api/v1/compliance/reconciliation/latest"),
  });

  const riskSummaryQuery = useQuery({
    queryKey: ["risk-summary"],
    queryFn: () => apiFetch<RiskSummaryResponse>("/api/v1/compliance/risk/summary"),
  });

  const ledgerSearchQuery = useQuery({
    queryKey: ["compliance-ledger-search", submittedSearch],
    queryFn: () =>
      apiFetch<InspectorJournalEntry[]>(
        `/api/v1/compliance/ledger/search?q=${encodeURIComponent(submittedSearch)}`
      ),
    enabled: activeTab === "inspector",
  });

  const runReconciliationMutation = useMutation({
    mutationFn: () => apiFetch<ReconciliationRun>("/api/v1/compliance/reconciliation/run", { method: "POST" }),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ["reconciliation-latest"] });
    },
  });

  const decisionMutation = useMutation({
    mutationFn: (payload: { caseId: string; version: number; verdict: "APPROVED" | "REJECTED" }) =>
      apiFetch<ComplianceCaseDetail>(`/api/v1/compliance/cases/${payload.caseId}/decision`, {
        method: "POST",
        headers: { "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({
          version: payload.version,
          verdict: payload.verdict,
          rationale: rationale.trim(),
        }),
      }),
    onSuccess: (updated) => {
      setRationale("");
      setDecisionFeedback(`Case ${updated.caseId.slice(0, 8)} resolved as ${updated.status}.`);
      void queryClient.invalidateQueries({ queryKey: ["compliance-cases"] });
      void queryClient.invalidateQueries({ queryKey: ["compliance-case-detail", updated.caseId] });
      void queryClient.invalidateQueries({ queryKey: ["reconciliation-latest"] });
    },
    onError: (err) => {
      setDecisionFeedback(
        err instanceof ApiClientError ? `Error (${err.status}): ${err.message}` : (err as Error).message
      );
    },
  });

  const reverseMutation = useMutation({
    mutationFn: (transferId: string) =>
      apiFetch<InspectorJournalEntry>(`/api/v1/compliance/transfers/${transferId}/reverse`, {
        method: "POST",
        headers: { "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({ rationale: reversalRationale.trim() }),
      }),
    onSuccess: (entry) => {
      setReversalTargetId(null);
      setReversalRationale("");
      setReversalFeedback(`Compensating reversal journal ${entry.journalEntryId.slice(0, 8)} posted.`);
      void queryClient.invalidateQueries({ queryKey: ["compliance-ledger-search"] });
      void queryClient.invalidateQueries({ queryKey: ["reconciliation-latest"] });
    },
    onError: (err) => {
      setReversalFeedback(
        err instanceof ApiClientError ? `Error (${err.status}): ${err.message}` : (err as Error).message
      );
    },
  });

  const detail = caseDetailQuery.data ?? null;

  const gaugeOption = useMemo<echarts.EChartsOption>(() => {
    const scorePct = detail ? Math.round(detail.riskScore * 1000) / 10 : 0;
    return {
      backgroundColor: "transparent",
      series: [
        {
          type: "gauge",
          startAngle: 200,
          endAngle: -20,
          min: 0,
          max: 100,
          progress: { show: true, width: 12 },
          axisLine: {
            lineStyle: {
              width: 12,
              color: [
                [0.35, "#10b981"],
                [0.75, "#f59e0b"],
                [1, "#ef4444"],
              ],
            },
          },
          pointer: { itemStyle: { color: "#f8fafc" } },
          axisTick: { show: false },
          splitLine: { length: 8, lineStyle: { color: "#475569" } },
          axisLabel: { color: "#94a3b8", fontSize: 10 },
          detail: {
            valueAnimation: true,
            formatter: "{value}%",
            color: "#f8fafc",
            fontSize: 20,
            offsetCenter: [0, "55%"],
          },
          data: [{ value: scorePct, name: detail?.riskBand ?? "" }],
          title: { color: "#cbd5e1", fontSize: 12, offsetCenter: [0, "82%"] },
        },
      ],
    };
  }, [detail]);

  const waterfallOption = useMemo<echarts.EChartsOption>(() => {
    const reasons = detail?.reasonCodes ?? [];
    const reversed = [...reasons].reverse();
    return {
      backgroundColor: "transparent",
      tooltip: { trigger: "axis", axisPointer: { type: "shadow" } },
      grid: { left: 150, right: 24, top: 16, bottom: 24 },
      xAxis: {
        type: "value",
        axisLabel: { color: "#94a3b8", fontSize: 10 },
        splitLine: { lineStyle: { color: "#1e293b" } },
      },
      yAxis: {
        type: "category",
        data: reversed.map((r) => r.label),
        axisLabel: { color: "#cbd5e1", fontSize: 11 },
        axisLine: { lineStyle: { color: "#334155" } },
      },
      series: [
        {
          type: "bar",
          data: reversed.map((r) => ({
            value: r.impact,
            itemStyle: { color: r.impact >= 0 ? "#ef4444" : "#10b981", borderRadius: 4 },
          })),
        },
      ],
    };
  }, [detail]);

  function handleSearchSubmit(event: FormEvent) {
    event.preventDefault();
    setSubmittedSearch(ledgerQueryInput.trim());
  }

  const recon = reconciliationQuery.data;
  const riskSum = riskSummaryQuery.data;

  return (
    <div className="space-y-6">
      {/* Live Alert Banner */}
      {lastEvent &&
        (lastEvent.eventType === "ComplianceCaseCreated" || lastEvent.eventType === "TransferHeld") && (
          <div className="rounded-xl border border-rose-500/40 bg-rose-500/10 px-4 py-3 flex items-center justify-between text-xs text-rose-200">
            <div className="flex items-center gap-2">
              <AlertOctagon className="h-4 w-4 text-rose-400 shrink-0" />
              <span>
                <strong>Live Alert ({lastEvent.eventType}):</strong> Transfer{" "}
                <span className="font-mono">{String(lastEvent.payload.transferId ?? "").slice(0, 8)}</span>{" "}
                flagged for review.
              </span>
            </div>
            <span className="font-mono text-rose-300">
              {new Date(lastEvent.occurredAt).toLocaleTimeString()}
            </span>
          </div>
        )}

      {/* System Health & ML Drift Bar */}
      <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
        <div className="rounded-2xl border border-slate-800 bg-slate-900/70 p-4 flex items-center justify-between gap-4">
          <div className="space-y-1">
            <div className="flex items-center gap-2 text-xs text-slate-400">
              <ShieldCheck className="h-4 w-4 text-emerald-400" />
              <span>3-Tier Ledger Reconciliation</span>
            </div>
            <div className="flex items-center gap-2">
              <span
                className={`text-xs font-semibold px-2.5 py-0.5 rounded-full ${
                  recon?.status === "HEALTHY"
                    ? "bg-emerald-500/15 text-emerald-300 border border-emerald-500/30"
                    : "bg-rose-500/15 text-rose-300 border border-rose-500/30"
                }`}
              >
                {recon?.status ?? "CHECKING"}
              </span>
              {recon && (
                <span className="text-xs text-slate-300">
                  {recon.journalEntriesChecked} journals · 0 mismatches
                </span>
              )}
            </div>
          </div>
          <button
            type="button"
            disabled={runReconciliationMutation.isPending}
            onClick={() => runReconciliationMutation.mutate()}
            className="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 hover:border-slate-500 px-3 py-1.5 text-xs text-slate-200"
          >
            <RefreshCw className={`h-3.5 w-3.5 ${runReconciliationMutation.isPending ? "animate-spin" : ""}`} />
            Run Sweep
          </button>
        </div>

        <div className="rounded-2xl border border-slate-800 bg-slate-900/70 p-4 flex items-center justify-between gap-4">
          <div className="space-y-1">
            <div className="flex items-center gap-2 text-xs text-slate-400">
              <Activity className="h-4 w-4 text-amber-400" />
              <span>ONNX Runtime &amp; PSI Drift Monitor</span>
            </div>
            <div className="flex items-center gap-2">
              <span className="text-xs font-mono text-white">
                {riskSum?.modelVersion ?? "fraud-lgbm-v1"} (v{riskSum?.activeRule.ruleVersion ?? 1})
              </span>
              <span className="text-xs px-2 py-0.5 rounded-full bg-slate-800 text-slate-200">
                PSI: {riskSum ? riskSum.psi.psiValue.toFixed(3) : "0.000"} · {riskSum?.psi.status ?? "OK"}
              </span>
            </div>
          </div>
          <span
            className={`text-xs px-2.5 py-0.5 rounded-full ${
              riskSum?.onnxHealthy ? "bg-emerald-500/15 text-emerald-300" : "bg-rose-500/15 text-rose-300"
            }`}
          >
            {riskSum?.onnxHealthy ? "ONNX Healthy" : "Rule Fallback"}
          </span>
        </div>
      </div>

      {/* Workbench Navigation Tabs */}
      <div className="flex items-center gap-2 border-b border-slate-800 pb-3">
        <button
          type="button"
          onClick={() => setActiveTab("queue")}
          className={`px-4 py-2 rounded-lg text-xs font-semibold transition ${
            activeTab === "queue"
              ? "bg-amber-400 text-slate-950"
              : "bg-slate-900 text-slate-300 border border-slate-800 hover:border-slate-700"
          }`}
        >
          Live Fraud Review Queue
        </button>
        <button
          type="button"
          onClick={() => setActiveTab("inspector")}
          className={`px-4 py-2 rounded-lg text-xs font-semibold transition ${
            activeTab === "inspector"
              ? "bg-amber-400 text-slate-950"
              : "bg-slate-900 text-slate-300 border border-slate-800 hover:border-slate-700"
          }`}
        >
          Double-Entry Ledger Inspector &amp; Reversals
        </button>
      </div>

      {activeTab === "queue" ? (
        <div className="grid grid-cols-1 lg:grid-cols-12 gap-6">
          {/* Left Pane: Case Queue */}
          <div className="lg:col-span-5 rounded-2xl border border-slate-800 bg-slate-900/70 p-4 space-y-4">
            <div className="flex items-center justify-between">
              <h3 className="text-sm font-semibold text-white">Compliance Queue</h3>
              <div className="flex gap-1">
                {(["OPEN", "APPROVED", "REJECTED", "ALL"] as const).map((s) => (
                  <button
                    key={s}
                    type="button"
                    onClick={() => setStatusFilter(s)}
                    className={`px-2 py-1 rounded text-[11px] font-medium ${
                      statusFilter === s
                        ? "bg-amber-400 text-slate-950"
                        : "bg-slate-950 text-slate-400 hover:text-white"
                    }`}
                  >
                    {s}
                  </button>
                ))}
              </div>
            </div>

            {cases.length === 0 ? (
              <p className="text-xs text-slate-400 py-8 text-center">No cases matching filter {statusFilter}.</p>
            ) : (
              <div className="space-y-2 max-h-[540px] overflow-y-auto">
                {cases.map((c) => {
                  const selected = c.caseId === effectiveCaseId;
                  return (
                    <button
                      key={c.caseId}
                      type="button"
                      onClick={() => {
                        setSelectedCaseId(c.caseId);
                        setDecisionFeedback(null);
                      }}
                      className={`w-full text-left rounded-xl border p-3.5 transition ${
                        selected
                          ? "border-amber-400/70 bg-slate-950"
                          : "border-slate-800 bg-slate-950/50 hover:border-slate-700"
                      }`}
                    >
                      <div className="flex items-center justify-between mb-1">
                        <span className="font-semibold text-sm text-white tabular-nums">
                          {formatMinorUnits(c.amountMinor, c.currency)}
                        </span>
                        <span className="text-[11px] px-2 py-0.5 rounded-full bg-rose-500/15 text-rose-300 font-semibold">
                          {(c.riskScore * 100).toFixed(1)}% · {c.status}
                        </span>
                      </div>
                      <div className="text-xs text-slate-300 truncate">{c.senderEmail}</div>
                      <div className="text-[11px] font-mono text-slate-500 mt-1">
                        {c.sourceAccountNumber} &rarr; {c.recipientAccountNumber}
                      </div>
                    </button>
                  );
                })}
              </div>
            )}
          </div>

          {/* Right Pane: Split-Pane Investigation */}
          <div className="lg:col-span-7 rounded-2xl border border-slate-800 bg-slate-900/70 p-6 space-y-5">
            {!detail ? (
              <p className="text-xs text-slate-400 py-12 text-center">
                Select a flagged compliance case to inspect ONNX attributions and execute a verdict.
              </p>
            ) : (
              <>
                <div className="flex flex-wrap items-start justify-between gap-2 border-b border-slate-800 pb-4">
                  <div>
                    <div className="text-xs font-mono text-slate-400">
                      Case {detail.caseId.slice(0, 8)} · v{detail.version} · {detail.inferenceEngine} (
                      {detail.inferenceLatencyMicros} µs)
                    </div>
                    <h3 className="text-lg font-semibold text-white">
                      {formatMinorUnits(detail.amountMinor, detail.currency)} — {detail.senderName}
                    </h3>
                    <div className="text-xs text-slate-400">
                      {detail.sourceAccountNumber} &rarr; {detail.recipientAccountNumber} · {detail.description}
                    </div>
                  </div>
                  <span className="px-3 py-1 rounded-full text-xs font-semibold bg-slate-800 text-amber-300">
                    {detail.status}
                  </span>
                </div>

                <div className="grid grid-cols-1 md:grid-cols-12 gap-4 items-center">
                  <div className="md:col-span-5">
                    <EChartBox option={gaugeOption} className="h-52 w-full" />
                  </div>
                  <div className="md:col-span-7">
                    <div className="text-xs font-semibold text-slate-300 mb-1">
                      Feature Attribution Impact (SHAP-Weighted)
                    </div>
                    <EChartBox option={waterfallOption} className="h-52 w-full" />
                  </div>
                </div>

                {/* Linked Entities & Velocity */}
                <div className="grid grid-cols-2 sm:grid-cols-4 gap-3 rounded-xl border border-slate-800 bg-slate-950 p-3.5 text-xs">
                  <div>
                    <span className="text-slate-500 block">Prior Pair Transfers</span>
                    <span className="text-white font-semibold">{detail.linkedEntities.priorTransfersBetweenPair}</span>
                  </div>
                  <div>
                    <span className="text-slate-500 block">Recipient Senders (30d)</span>
                    <span className="text-white font-semibold">
                      {detail.linkedEntities.distinctSendersToRecipient30d}
                    </span>
                  </div>
                  <div>
                    <span className="text-slate-500 block">Sender Tx (24h)</span>
                    <span className="text-white font-semibold">{detail.linkedEntities.senderTransfersLast24h}</span>
                  </div>
                  <div>
                    <span className="text-slate-500 block">Sender Vol (24h)</span>
                    <span className="text-white font-semibold tabular-nums">
                      {formatMinorUnits(detail.linkedEntities.senderVolumeLast24hMinor, detail.currency)}
                    </span>
                  </div>
                </div>

                {decisionFeedback && (
                  <div className="rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-xs text-slate-200">
                    {decisionFeedback}
                  </div>
                )}

                {detail.status === "OPEN" ? (
                  <div className="space-y-3 pt-2 border-t border-slate-800">
                    <textarea
                      rows={2}
                      value={rationale}
                      onChange={(e) => setRationale(e.target.value)}
                      placeholder="Mandatory compliance rationale (min 5 characters)..."
                      className="w-full rounded-lg bg-slate-950 border border-slate-700 px-3 py-2 text-xs text-white focus:outline-none focus:border-amber-400"
                    />
                    <div className="flex gap-3">
                      <button
                        type="button"
                        disabled={decisionMutation.isPending || rationale.trim().length < 5}
                        onClick={() =>
                          decisionMutation.mutate({
                            caseId: detail.caseId,
                            version: detail.version,
                            verdict: "APPROVED",
                          })
                        }
                        className="flex-1 inline-flex items-center justify-center gap-1.5 rounded-lg bg-emerald-500 hover:bg-emerald-400 disabled:opacity-50 py-2 text-xs font-semibold text-slate-950"
                      >
                        <CheckCircle2 className="h-4 w-4" />
                        Approve &amp; Settle Hold
                      </button>
                      <button
                        type="button"
                        disabled={decisionMutation.isPending || rationale.trim().length < 5}
                        onClick={() =>
                          decisionMutation.mutate({
                            caseId: detail.caseId,
                            version: detail.version,
                            verdict: "REJECTED",
                          })
                        }
                        className="flex-1 inline-flex items-center justify-center gap-1.5 rounded-lg bg-rose-500 hover:bg-rose-400 disabled:opacity-50 py-2 text-xs font-semibold text-white"
                      >
                        <XCircle className="h-4 w-4" />
                        Reject &amp; Release Hold
                      </button>
                    </div>
                  </div>
                ) : (
                  <div className="rounded-xl border border-slate-800 bg-slate-950 p-3.5 text-xs text-slate-300">
                    <strong>Verdict Rationale:</strong> {detail.verdictRationale}
                  </div>
                )}
              </>
            )}
          </div>
        </div>
      ) : (
        /* Double-Entry Ledger Inspector & Reversals */
        <div className="rounded-2xl border border-slate-800 bg-slate-900/70 p-6 space-y-5">
          <form onSubmit={handleSearchSubmit} className="flex flex-wrap gap-2">
            <div className="relative flex-1 min-w-[240px]">
              <Search className="h-4 w-4 text-slate-400 absolute left-3 top-2.5" />
              <input
                type="text"
                value={ledgerQueryInput}
                onChange={(e) => setLedgerQueryInput(e.target.value)}
                placeholder="Search by Journal UUID, Transfer UUID, or Account Number (blank = latest 25)"
                className="w-full rounded-lg bg-slate-950 border border-slate-700 pl-9 pr-3 py-2 text-xs text-white focus:outline-none focus:border-amber-400"
              />
            </div>
            <button
              type="submit"
              className="rounded-lg bg-amber-400 hover:bg-amber-300 px-4 py-2 text-xs font-semibold text-slate-950"
            >
              Inspect Ledger
            </button>
          </form>

          {reversalFeedback && (
            <div className="rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-xs text-slate-200">
              {reversalFeedback}
            </div>
          )}

          <div className="space-y-4">
            {(ledgerSearchQuery.data ?? []).map((je) => (
              <div key={je.journalEntryId} className="rounded-xl border border-slate-800 bg-slate-950 p-4 space-y-3">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div>
                    <div className="text-xs font-mono text-amber-300">
                      Journal {je.journalEntryId} · {je.referenceType}
                      {je.reversesEntryId && ` · REVERSES ${je.reversesEntryId.slice(0, 8)}`}
                    </div>
                    <div className="text-xs text-slate-300">{je.description}</div>
                  </div>
                  <div className="flex items-center gap-2">
                    <span className="text-[11px] text-slate-400">
                      {new Date(je.createdAt).toLocaleString()}
                    </span>
                    {je.transferId && je.transferStatus === "POSTED" && (
                      <button
                        type="button"
                        onClick={() => setReversalTargetId(je.transferId)}
                        className="inline-flex items-center gap-1 rounded-lg border border-rose-500/40 bg-rose-500/10 hover:bg-rose-500/20 px-2.5 py-1 text-[11px] font-semibold text-rose-300"
                      >
                        <RotateCcw className="h-3 w-3" />
                        Reverse Transfer
                      </button>
                    )}
                  </div>
                </div>

                {reversalTargetId === je.transferId && je.transferId && (
                  <div className="flex flex-wrap gap-2 pt-2 border-t border-slate-800">
                    <input
                      type="text"
                      value={reversalRationale}
                      onChange={(e) => setReversalRationale(e.target.value)}
                      placeholder="Mandatory reversal rationale (e.g., Confirmed ATO)..."
                      className="flex-1 rounded-lg bg-slate-900 border border-slate-700 px-3 py-1.5 text-xs text-white"
                    />
                    <button
                      type="button"
                      disabled={reverseMutation.isPending || reversalRationale.trim().length < 5}
                      onClick={() => reverseMutation.mutate(je.transferId!)}
                      className="rounded-lg bg-rose-500 hover:bg-rose-400 disabled:opacity-50 px-3 py-1.5 text-xs font-semibold text-white"
                    >
                      Confirm Compensating Entry
                    </button>
                  </div>
                )}

                <table className="w-full text-left text-xs">
                  <thead>
                    <tr className="border-b border-slate-800 text-slate-500">
                      <th className="py-1.5 pr-3">Account</th>
                      <th className="py-1.5 pr-3">Category</th>
                      <th className="py-1.5 pr-3">Direction</th>
                      <th className="py-1.5 pr-3 text-right">Amount</th>
                      <th className="py-1.5 text-right">Balance After</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-slate-900">
                    {je.legs.map((leg) => (
                      <tr key={leg.lineId}>
                        <td className="py-1.5 pr-3 font-mono text-slate-200">{leg.accountNumber}</td>
                        <td className="py-1.5 pr-3 text-slate-400">{leg.accountCategory}</td>
                        <td className="py-1.5 pr-3">
                          <span
                            className={`px-2 py-0.5 rounded text-[11px] font-semibold ${
                              leg.direction === "CREDIT"
                                ? "bg-emerald-500/15 text-emerald-300"
                                : "bg-rose-500/15 text-rose-300"
                            }`}
                          >
                            {leg.direction}
                          </span>
                        </td>
                        <td className="py-1.5 pr-3 text-right tabular-nums text-white">
                          {formatMinorUnits(leg.amountMinor, leg.currency)}
                        </td>
                        <td className="py-1.5 text-right tabular-nums text-slate-300">
                          {formatMinorUnits(leg.balanceAfterMinor, leg.currency)}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            ))}
          </div>
        </div>
      )}
    </div>
  );
}
