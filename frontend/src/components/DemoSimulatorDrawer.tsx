import { useState } from "react";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { Sparkles, ChevronUp, ChevronDown, UserCheck, ShieldAlert, Zap, Play } from "lucide-react";
import { apiFetch, type AuthResponse } from "../lib/api";
import { useAuthStore, type UserRole } from "../store/authStore";
import type { TransferResponse } from "../types/banking";
import { StepUpMfaModal } from "./StepUpMfaModal";

type DemoScenario = "NORMAL_TRANSFER" | "MEDIUM_MFA" | "HIGH_HOLD" | "CONCURRENT_BURST";

interface TriggerResult {
  scenario: DemoScenario;
  transfer?: TransferResponse;
  totalRequests?: number;
  posted?: number;
  awaitingMfa?: number;
  heldForReview?: number;
  rejectedOrFailed?: number;
  elapsedMs?: number;
  aliceAvailableBalanceMinor?: number;
}

export function DemoSimulatorDrawer() {
  const queryClient = useQueryClient();
  const { user, setSession } = useAuthStore();
  const [open, setOpen] = useState(false);
  const [statusLog, setStatusLog] = useState<string | null>(null);
  const [mfaTransfer, setMfaTransfer] = useState<TransferResponse | null>(null);

  const switchRoleMutation = useMutation({
    mutationFn: (role: UserRole) =>
      apiFetch<AuthResponse>("/api/v1/demo/switch-role", {
        method: "POST",
        body: JSON.stringify({ role }),
        skipAuthRefresh: true,
      }),
    onSuccess: (data) => {
      setSession(data.accessToken, data.user);
      setStatusLog(`Switched session to ${data.user.fullName} (${data.user.role}).`);
      void queryClient.invalidateQueries();
    },
  });

  const triggerMutation = useMutation({
    mutationFn: (scenario: DemoScenario) =>
      apiFetch<TriggerResult>("/api/v1/demo/trigger", {
        method: "POST",
        body: JSON.stringify({ scenario }),
      }),
    onSuccess: (res) => {
      void queryClient.invalidateQueries({ queryKey: ["accounts"] });
      void queryClient.invalidateQueries({ queryKey: ["ledger"] });
      void queryClient.invalidateQueries({ queryKey: ["transfers"] });
      void queryClient.invalidateQueries({ queryKey: ["compliance-cases"] });
      void queryClient.invalidateQueries({ queryKey: ["reconciliation-latest"] });

      if (res.scenario === "CONCURRENT_BURST") {
        setStatusLog(
          `20-thread burst finished in ${res.elapsedMs}ms: ${res.posted} POSTED, ` +
            `${res.awaitingMfa} MFA, ${res.heldForReview} HELD, ${res.rejectedOrFailed} failed.`
        );
      } else if (res.transfer) {
        if (res.transfer.status === "AWAITING_MFA") {
          setMfaTransfer(res.transfer);
        }
        setStatusLog(
          `${res.scenario}: ${res.transfer.status} (${(res.transfer.riskScore * 100).toFixed(1)}% · ${res.transfer.riskBand})`
        );
      }
    },
    onError: (err) => {
      setStatusLog(`Demo trigger error: ${(err as Error).message}`);
    },
  });

  return (
    <>
      <div className="fixed bottom-4 right-4 z-40 w-80 max-w-[calc(100vw-2rem)]">
        <div className="rounded-2xl border border-emerald-500/40 bg-slate-900/95 shadow-2xl backdrop-blur">
          <button
            type="button"
            onClick={() => setOpen((v) => !v)}
            className="w-full px-4 py-3 flex items-center justify-between text-xs font-semibold text-white"
          >
            <span className="flex items-center gap-2 text-emerald-400">
              <Sparkles className="h-4 w-4" />
              Recruiter Demo &amp; Traffic Simulator
            </span>
            {open ? <ChevronDown className="h-4 w-4 text-slate-400" /> : <ChevronUp className="h-4 w-4 text-slate-400" />}
          </button>

          {open && (
            <div className="px-4 pb-4 pt-1 space-y-3 border-t border-slate-800 text-xs">
              <div className="space-y-1.5">
                <div className="text-[11px] font-medium text-slate-400">One-Click Role Switch</div>
                <div className="grid grid-cols-2 gap-2">
                  <button
                    type="button"
                    disabled={switchRoleMutation.isPending}
                    onClick={() => switchRoleMutation.mutate("CUSTOMER")}
                    className={`rounded-lg px-2.5 py-2 font-semibold flex items-center justify-center gap-1 border ${
                      user?.role === "CUSTOMER"
                        ? "border-emerald-500 bg-emerald-500/15 text-emerald-300"
                        : "border-slate-700 bg-slate-950 text-slate-300 hover:border-slate-500"
                    }`}
                  >
                    <UserCheck className="h-3.5 w-3.5" />
                    Customer
                  </button>
                  <button
                    type="button"
                    disabled={switchRoleMutation.isPending}
                    onClick={() => switchRoleMutation.mutate("COMPLIANCE_OFFICER")}
                    className={`rounded-lg px-2.5 py-2 font-semibold flex items-center justify-center gap-1 border ${
                      user?.role === "COMPLIANCE_OFFICER"
                        ? "border-amber-400 bg-amber-400/15 text-amber-300"
                        : "border-slate-700 bg-slate-950 text-slate-300 hover:border-slate-500"
                    }`}
                  >
                    <ShieldAlert className="h-3.5 w-3.5" />
                    Officer
                  </button>
                </div>
              </div>

              <div className="space-y-1.5">
                <div className="text-[11px] font-medium text-slate-400">Live Traffic &amp; ML Triggers</div>
                <div className="grid grid-cols-1 gap-1.5">
                  <button
                    type="button"
                    disabled={triggerMutation.isPending}
                    onClick={() => triggerMutation.mutate("NORMAL_TRANSFER")}
                    className="w-full rounded-lg border border-slate-700 bg-slate-950 hover:border-emerald-500/50 px-3 py-1.5 text-left text-slate-200 flex items-center gap-2"
                  >
                    <Play className="h-3.5 w-3.5 text-emerald-400" />
                    Fire Normal Transfer (4,500 XAF · LOW)
                  </button>
                  <button
                    type="button"
                    disabled={triggerMutation.isPending}
                    onClick={() => triggerMutation.mutate("MEDIUM_MFA")}
                    className="w-full rounded-lg border border-slate-700 bg-slate-950 hover:border-amber-400/50 px-3 py-1.5 text-left text-slate-200 flex items-center gap-2"
                  >
                    <Play className="h-3.5 w-3.5 text-amber-400" />
                    Trigger Medium-Risk MFA Challenge
                  </button>
                  <button
                    type="button"
                    disabled={triggerMutation.isPending}
                    onClick={() => triggerMutation.mutate("HIGH_HOLD")}
                    className="w-full rounded-lg border border-slate-700 bg-slate-950 hover:border-rose-500/50 px-3 py-1.5 text-left text-slate-200 flex items-center gap-2"
                  >
                    <Play className="h-3.5 w-3.5 text-rose-400" />
                    Trigger High-Risk Fraud Hold
                  </button>
                  <button
                    type="button"
                    disabled={triggerMutation.isPending}
                    onClick={() => triggerMutation.mutate("CONCURRENT_BURST")}
                    className="w-full rounded-lg border border-sky-500/40 bg-sky-500/10 hover:bg-sky-500/20 px-3 py-1.5 text-left text-sky-200 font-semibold flex items-center gap-2"
                  >
                    <Zap className="h-3.5 w-3.5 text-sky-400" />
                    Run 20-Request Concurrent Burst
                  </button>
                </div>
              </div>

              {statusLog && (
                <div className="rounded-lg border border-slate-800 bg-slate-950 px-2.5 py-2 text-[11px] text-slate-300">
                  {statusLog}
                </div>
              )}
            </div>
          )}
        </div>
      </div>

      {mfaTransfer && (
        <StepUpMfaModal
          transfer={mfaTransfer}
          onClose={() => setMfaTransfer(null)}
          onVerified={(updated) => {
            setMfaTransfer(null);
            setStatusLog(`MFA verified! Transfer ${updated.id.slice(0, 8)} settled as POSTED.`);
          }}
        />
      )}
    </>
  );
}
