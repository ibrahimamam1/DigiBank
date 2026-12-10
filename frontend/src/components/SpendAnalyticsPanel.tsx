import { useMemo } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import type * as echarts from "echarts";
import { TrendingUp, RefreshCw, CalendarCheck, AlertTriangle } from "lucide-react";
import { apiFetch } from "../lib/api";
import { formatMinorUnits } from "../lib/money";
import type { AccountAnalyticsResponse, AccountSummary } from "../types/banking";
import { EChartBox } from "./EChartBox";

interface SpendAnalyticsPanelProps {
  account: AccountSummary;
  onAnomaliesLoaded?: (byLineId: Record<string, { severity: "MODERATE" | "HIGH"; explanation: string }>) => void;
}

export function SpendAnalyticsPanel({ account }: SpendAnalyticsPanelProps) {
  const queryClient = useQueryClient();

  const analyticsQuery = useQuery({
    queryKey: ["analytics", account.id],
    queryFn: () => apiFetch<AccountAnalyticsResponse>(`/api/v1/analytics/accounts/${account.id}`),
  });

  const refreshMutation = useMutation({
    mutationFn: () =>
      apiFetch<AccountAnalyticsResponse>(`/api/v1/analytics/accounts/${account.id}/refresh`, {
        method: "POST",
      }),
    onSuccess: (updated) => {
      queryClient.setQueryData(["analytics", account.id], updated);
    },
  });

  const data = analyticsQuery.data;

  const chartOption = useMemo<echarts.EChartsOption>(() => {
    if (!data) {
      return {};
    }
    const hist = data.historicalSeries;
    const fc = data.forecastSeries;
    const allDates = [...hist.map((p) => p.date), ...fc.map((p) => p.date)];
    const histLen = hist.length;
    const lastHistValue = histLen > 0 ? hist[histLen - 1].balanceMinor / 100 : 0;

    const histSeries = [...hist.map((p) => p.balanceMinor / 100), ...fc.map(() => null)];
    // Bridge forecast seamlessly from the final historical balance point
    const forecastP50 = [
      ...hist.map((_, i) => (i === histLen - 1 ? lastHistValue : null)),
      ...fc.map((p) => p.projectedBalanceMinor / 100),
    ];
    const bandBase = [
      ...hist.map((_, i) => (i === histLen - 1 ? lastHistValue : null)),
      ...fc.map((p) => p.lowerBoundMinor / 100),
    ];
    const bandSpan = [
      ...hist.map((_, i) => (i === histLen - 1 ? 0 : null)),
      ...fc.map((p) => Math.max(0, (p.upperBoundMinor - p.lowerBoundMinor) / 100)),
    ];

    const billMarkers = data.recurringBills
      .map((bill) => {
        const idx = fc.findIndex((p) => p.date === bill.nextDueDate);
        if (idx < 0) {
          return null;
        }
        return {
          name: bill.merchantLabel,
          coord: [bill.nextDueDate, fc[idx].projectedBalanceMinor / 100],
          value: `-${formatMinorUnits(bill.expectedAmountMinor, data.currency)}`,
        };
      })
      .filter((x): x is NonNullable<typeof x> => x !== null);

    return {
      backgroundColor: "transparent",
      tooltip: {
        trigger: "axis",
        backgroundColor: "#0f172a",
        borderColor: "#334155",
        textStyle: { color: "#f8fafc", fontSize: 11 },
      },
      legend: {
        data: ["Historical Balance", "30d Forecast (p50)", "p10–p90 Confidence"],
        textStyle: { color: "#94a3b8", fontSize: 11 },
        top: 0,
      },
      grid: { left: 56, right: 20, top: 36, bottom: 28 },
      xAxis: {
        type: "category",
        data: allDates,
        boundaryGap: false,
        axisLabel: { color: "#94a3b8", fontSize: 10 },
        axisLine: { lineStyle: { color: "#334155" } },
      },
      yAxis: {
        type: "value",
        scale: true,
        axisLabel: {
          color: "#94a3b8",
          fontSize: 10,
          formatter: (val: number) => `$${val.toLocaleString()}`,
        },
        splitLine: { lineStyle: { color: "#1e293b" } },
      },
      series: [
        {
          name: "Confidence Lower",
          type: "line",
          data: bandBase,
          lineStyle: { opacity: 0 },
          stack: "confidence-band",
          symbol: "none",
          silent: true,
          tooltip: { show: false },
        },
        {
          name: "p10–p90 Confidence",
          type: "line",
          data: bandSpan,
          lineStyle: { opacity: 0 },
          areaStyle: { color: "rgba(56, 189, 248, 0.16)" },
          stack: "confidence-band",
          symbol: "none",
        },
        {
          name: "Historical Balance",
          type: "line",
          data: histSeries,
          smooth: true,
          showSymbol: false,
          lineStyle: { width: 2.5, color: "#10b981" },
          itemStyle: { color: "#10b981" },
        },
        {
          name: "30d Forecast (p50)",
          type: "line",
          data: forecastP50,
          smooth: true,
          showSymbol: false,
          lineStyle: { width: 2.5, type: "dashed", color: "#38bdf8" },
          itemStyle: { color: "#38bdf8" },
          markPoint:
            billMarkers.length > 0
              ? {
                  symbolSize: 38,
                  itemStyle: { color: "#f59e0b" },
                  label: { color: "#020617", fontSize: 9, fontWeight: "bold" },
                  data: billMarkers,
                }
              : undefined,
        },
      ],
    };
  }, [data]);

  return (
    <section className="rounded-2xl border border-slate-800 bg-slate-900/70 p-6 space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <div className="flex items-center gap-2">
            <TrendingUp className="h-4 w-4 text-sky-400" />
            <h3 className="text-base font-semibold text-white">
              Cash-Flow Forecast &amp; Spend Intelligence — {account.accountNumber}
            </h3>
          </div>
          <p className="text-xs text-slate-400">
            60-day historical trajectory transitioning into a 30-day p10/p50/p90 forecast with detected recurring bills.
          </p>
        </div>
        <button
          type="button"
          disabled={refreshMutation.isPending}
          onClick={() => refreshMutation.mutate()}
          className="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 hover:border-slate-500 px-3 py-1.5 text-xs text-slate-200"
        >
          <RefreshCw className={`h-3.5 w-3.5 ${refreshMutation.isPending ? "animate-spin" : ""}`} />
          Recompute Forecast
        </button>
      </div>

      {analyticsQuery.isLoading ? (
        <div className="h-64 flex items-center justify-center text-xs text-slate-400">
          Loading precomputed analytics...
        </div>
      ) : (
        <EChartBox option={chartOption} className="h-72 w-full" />
      )}

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
        {/* Detected Recurring Bills */}
        <div className="rounded-xl border border-slate-800 bg-slate-950/70 p-4 space-y-3">
          <div className="flex items-center gap-2 text-xs font-semibold text-amber-300">
            <CalendarCheck className="h-4 w-4" />
            <span>Detected Recurring Bills ({data?.recurringBills.length ?? 0})</span>
          </div>
          {(data?.recurringBills ?? []).length === 0 ? (
            <p className="text-xs text-slate-500">
              No periodic recurring obligations detected yet (requires 2+ consistent intervals).
            </p>
          ) : (
            <div className="space-y-2">
              {data!.recurringBills.map((bill) => (
                <div
                  key={bill.id}
                  className="flex items-center justify-between rounded-lg border border-slate-800 bg-slate-900 px-3 py-2 text-xs"
                >
                  <div>
                    <div className="text-white font-medium">{bill.merchantLabel}</div>
                    <div className="text-[11px] text-slate-400">
                      Every ~{bill.intervalDays}d · Next due {bill.nextDueDate} ·{" "}
                      {Math.round(bill.confidence * 100)}% conf
                    </div>
                  </div>
                  <span className="font-semibold text-amber-300 tabular-nums">
                    {formatMinorUnits(bill.expectedAmountMinor, data!.currency)}
                  </span>
                </div>
              ))}
            </div>
          )}
        </div>

        {/* Spend Anomalies (Modified Z-Score) */}
        <div className="rounded-xl border border-slate-800 bg-slate-950/70 p-4 space-y-3">
          <div className="flex items-center gap-2 text-xs font-semibold text-rose-300">
            <AlertTriangle className="h-4 w-4" />
            <span>90-Day Spend Anomalies ({data?.anomalies.length ?? 0})</span>
          </div>
          {(data?.anomalies ?? []).length === 0 ? (
            <p className="text-xs text-slate-500">
              No statistical spend outliers detected (Modified Z-score &lt; 3.5 across categories).
            </p>
          ) : (
            <div className="space-y-2 max-h-48 overflow-y-auto">
              {data!.anomalies.map((anom) => (
                <div
                  key={anom.id}
                  className="rounded-lg border border-rose-500/30 bg-rose-500/5 px-3 py-2 text-xs"
                >
                  <div className="flex items-center justify-between">
                    <span className="font-semibold text-rose-300">
                      {anom.category} · {anom.severity} (Z = {anom.modifiedZScore.toFixed(1)})
                    </span>
                    <span className="font-bold text-white tabular-nums">
                      {formatMinorUnits(anom.amountMinor, data!.currency)}
                    </span>
                  </div>
                  <div className="text-[11px] text-slate-300 mt-0.5">{anom.explanation}</div>
                </div>
              ))}
            </div>
          )}
        </div>
      </div>
    </section>
  );
}
