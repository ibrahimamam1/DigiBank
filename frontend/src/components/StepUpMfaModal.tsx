import { useEffect, useState, type FormEvent } from "react";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { ShieldAlert, Clock, KeyRound, X } from "lucide-react";
import { apiFetch, ApiClientError } from "../lib/api";
import { formatMinorUnits } from "../lib/money";
import type { TransferResponse } from "../types/banking";

interface StepUpMfaModalProps {
  transfer: TransferResponse;
  onClose: () => void;
  onVerified: (updated: TransferResponse) => void;
}

export function StepUpMfaModal({ transfer, onClose, onVerified }: StepUpMfaModalProps) {
  const queryClient = useQueryClient();
  const [otpCode, setOtpCode] = useState("");
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [secondsRemaining, setSecondsRemaining] = useState(() => {
    if (!transfer.mfaExpiresAt) {
      return 300;
    }
    return Math.max(0, Math.floor((new Date(transfer.mfaExpiresAt).getTime() - Date.now()) / 1000));
  });

  useEffect(() => {
    const timer = window.setInterval(() => {
      if (!transfer.mfaExpiresAt) {
        return;
      }
      const next = Math.max(0, Math.floor((new Date(transfer.mfaExpiresAt).getTime() - Date.now()) / 1000));
      setSecondsRemaining(next);
    }, 1000);
    return () => window.clearInterval(timer);
  }, [transfer.mfaExpiresAt]);

  const verifyMutation = useMutation({
    mutationFn: () =>
      apiFetch<TransferResponse>(`/api/v1/transfers/${transfer.id}/mfa/verify`, {
        method: "POST",
        body: JSON.stringify({ otpCode: otpCode.trim() }),
      }),
    onSuccess: (updated) => {
      void queryClient.invalidateQueries({ queryKey: ["accounts"] });
      void queryClient.invalidateQueries({ queryKey: ["ledger"] });
      void queryClient.invalidateQueries({ queryKey: ["transfers"] });
      onVerified(updated);
    },
    onError: (err) => {
      if (err instanceof ApiClientError) {
        setErrorMsg(err.message);
      } else {
        setErrorMsg((err as Error).message);
      }
    },
  });

  function handleSubmit(event: FormEvent) {
    event.preventDefault();
    setErrorMsg(null);
    verifyMutation.mutate();
  }

  const mins = String(Math.floor(secondsRemaining / 60)).padStart(2, "0");
  const secs = String(secondsRemaining % 60).padStart(2, "0");

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-slate-950/80 backdrop-blur-sm p-4">
      <div className="w-full max-w-md rounded-2xl border border-amber-500/40 bg-slate-900 p-6 shadow-2xl space-y-4">
        <div className="flex items-start justify-between gap-3">
          <div className="flex items-center gap-2.5 text-amber-400">
            <ShieldAlert className="h-5 w-5 shrink-0" />
            <div>
              <h3 className="text-base font-semibold text-white">Step-Up Verification Required</h3>
              <p className="text-xs text-slate-400">
                Medium risk band ({(transfer.riskScore * 100).toFixed(1)}%) — funds reserved in hold
              </p>
            </div>
          </div>
          <button
            type="button"
            onClick={onClose}
            className="text-slate-400 hover:text-white p-1"
            aria-label="Close modal"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        <div className="rounded-xl border border-slate-800 bg-slate-950 p-4 space-y-2 text-xs">
          <div className="flex justify-between">
            <span className="text-slate-400">Reserved Amount</span>
            <span className="text-white font-bold tabular-nums">
              {formatMinorUnits(transfer.amountMinor, transfer.currency)}
            </span>
          </div>
          <div className="flex justify-between">
            <span className="text-slate-400">Recipient Account</span>
            <span className="font-mono text-slate-200">{transfer.recipientAccountNumber}</span>
          </div>
          <div className="flex justify-between items-center">
            <span className="text-slate-400">Hold Expires In</span>
            <span className="inline-flex items-center gap-1 font-mono text-amber-300">
              <Clock className="h-3.5 w-3.5" />
              {mins}:{secs}
            </span>
          </div>
        </div>

        {transfer.reasonCodes.length > 0 && (
          <div className="space-y-1">
            <div className="text-[11px] font-medium text-slate-400">Top Risk Signals</div>
            <div className="flex flex-wrap gap-1.5">
              {transfer.reasonCodes.slice(0, 3).map((rc) => (
                <span
                  key={rc.feature}
                  className="text-[11px] px-2 py-0.5 rounded-full bg-amber-500/10 border border-amber-500/30 text-amber-300"
                >
                  {rc.label}
                </span>
              ))}
            </div>
          </div>
        )}

        {transfer.demoOtpCode && (
          <div className="rounded-xl border border-emerald-500/40 bg-emerald-500/10 px-3.5 py-2.5 flex items-center justify-between text-xs">
            <div>
              <span className="text-emerald-300 font-semibold block">Simulated SMS OTP (Demo Mode)</span>
              <span className="font-mono text-sm font-bold text-white tracking-widest">
                {transfer.demoOtpCode}
              </span>
            </div>
            <button
              type="button"
              onClick={() => setOtpCode(transfer.demoOtpCode!)}
              className="rounded-lg bg-emerald-500 hover:bg-emerald-400 px-2.5 py-1 text-[11px] font-semibold text-slate-950"
            >
              Autofill
            </button>
          </div>
        )}

        <form onSubmit={handleSubmit} className="space-y-3">
          <div>
            <label className="block text-xs text-slate-300 mb-1">6-Digit One-Time Code (Max 3 Attempts)</label>
            <input
              type="text"
              inputMode="numeric"
              pattern="\d{6}"
              maxLength={6}
              required
              value={otpCode}
              onChange={(e) => setOtpCode(e.target.value)}
              placeholder="123456"
              className="w-full rounded-lg bg-slate-950 border border-slate-700 px-3.5 py-2.5 text-center font-mono text-lg tracking-widest text-white focus:outline-none focus:border-amber-400"
            />
          </div>

          {errorMsg && (
            <div className="rounded-lg border border-rose-500/30 bg-rose-500/10 px-3 py-2 text-xs text-rose-300">
              {errorMsg}
            </div>
          )}

          <button
            type="submit"
            disabled={verifyMutation.isPending || secondsRemaining === 0}
            className="w-full rounded-lg bg-amber-400 hover:bg-amber-300 disabled:opacity-50 py-2.5 text-xs font-semibold text-slate-950 flex items-center justify-center gap-2 transition"
          >
            <KeyRound className="h-4 w-4" />
            {verifyMutation.isPending ? "Verifying & Settling Hold..." : "Verify OTP & Release Funds"}
          </button>
        </form>
      </div>
    </div>
  );
}
