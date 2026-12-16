import { useEffect, useState, type FormEvent } from "react";
import { AlertTriangle, Landmark, LogOut, Lock, Sparkles } from "lucide-react";
import { apiFetch, ApiClientError, refreshAccessToken, type AuthResponse } from "./lib/api";
import { useAuthStore, type UserRole } from "./store/authStore";
import { CustomerPortal } from "./components/CustomerPortal";
import { ComplianceWorkbench } from "./components/ComplianceWorkbench";
import { DemoSimulatorDrawer } from "./components/DemoSimulatorDrawer";
import { useBankingEvents } from "./hooks/useBankingEvents";

function DemoNoticeBanner() {
  return (
    <div
      role="status"
      className="w-full border-b border-amber-400/40 bg-amber-500/15 px-4 py-2.5 text-center text-xs sm:text-sm font-medium text-amber-200 flex items-center justify-center gap-2"
    >
      <AlertTriangle className="h-4 w-4 shrink-0 text-amber-400" aria-hidden="true" />
      <span>
        <strong className="font-semibold text-amber-100">Demo Project:</strong> This is a simulated portfolio
        application, not a real bank. Do not enter real credentials or personal banking data.
      </span>
    </div>
  );
}

export default function App() {
  const { user, activePortal, bootstrapped, setSession, setActivePortal, markBootstrapped, clearSession } =
    useAuthStore();
  const { connected: sseConnected, lastEvent } = useBankingEvents();

  const [mode, setMode] = useState<"login" | "register">("login");
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [fullName, setFullName] = useState("");
  const [errorMessage, setErrorMessage] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);

  useEffect(() => {
    void refreshAccessToken().finally(() => {
      markBootstrapped();
    });
  }, [markBootstrapped]);

  const canAccessCompliance = user?.role === "COMPLIANCE_OFFICER" || user?.role === "ADMIN";

  async function handleSubmit(event: FormEvent) {
    event.preventDefault();
    setErrorMessage(null);
    setSubmitting(true);
    try {
      const endpoint = mode === "login" ? "/api/v1/auth/login" : "/api/v1/auth/register";
      const payload = mode === "login" ? { email, password } : { email, password, fullName };
      const data = await apiFetch<AuthResponse>(endpoint, {
        method: "POST",
        body: JSON.stringify(payload),
        skipAuthRefresh: true,
      });
      setSession(data.accessToken, data.user);
      setPassword("");
    } catch (err) {
      if (err instanceof ApiClientError) {
        setErrorMessage(`${err.message}${err.correlationId ? ` (ref: ${err.correlationId.slice(0, 8)})` : ""}`);
      } else {
        setErrorMessage("Unable to reach banking API");
      }
    } finally {
      setSubmitting(false);
    }
  }

  async function handleLogout() {
    try {
      await apiFetch<void>("/api/v1/auth/logout", { method: "POST", skipAuthRefresh: true });
    } finally {
      clearSession();
    }
  }

  async function handleQuickDemo(role: UserRole) {
    setErrorMessage(null);
    setSubmitting(true);
    try {
      const data = await apiFetch<AuthResponse>("/api/v1/demo/switch-role", {
        method: "POST",
        body: JSON.stringify({ role }),
        skipAuthRefresh: true,
      });
      setSession(data.accessToken, data.user);
    } catch (err) {
      setErrorMessage(err instanceof ApiClientError ? err.message : "Demo login unavailable");
    } finally {
      setSubmitting(false);
    }
  }

  if (!bootstrapped) {
    return (
      <div className="min-h-screen flex items-center justify-center bg-slate-950 text-slate-300">
        Restoring encrypted session...
      </div>
    );
  }

  if (!user) {
    return (
      <div className="min-h-screen bg-slate-950 flex flex-col">
        <DemoNoticeBanner />
        <div className="flex-1 flex items-center justify-center px-4 py-8">
          <div className="w-full max-w-md rounded-2xl border border-slate-800 bg-slate-900/80 p-8 shadow-2xl">
          <div className="flex items-center gap-3 mb-6">
            <div className="h-10 w-10 rounded-xl bg-emerald-500/15 border border-emerald-500/30 flex items-center justify-center text-emerald-400">
              <Landmark className="h-5 w-5" />
            </div>
            <div>
              <h1 className="text-xl font-semibold text-white tracking-tight">DigiBank Core</h1>
              <p className="text-xs text-slate-400">Double-Entry Ledger &amp; Real-Time ML Risk</p>
            </div>
          </div>

          <div className="grid grid-cols-2 gap-2 p-1 rounded-xl bg-slate-950 border border-slate-800 mb-6">
            <button
              type="button"
              onClick={() => {
                setMode("login");
                setErrorMessage(null);
              }}
              className={`py-2 text-sm font-medium rounded-lg transition ${
                mode === "login" ? "bg-emerald-500 text-slate-950" : "text-slate-400 hover:text-white"
              }`}
            >
              Sign In
            </button>
            <button
              type="button"
              onClick={() => {
                setMode("register");
                setErrorMessage(null);
              }}
              className={`py-2 text-sm font-medium rounded-lg transition ${
                mode === "register" ? "bg-emerald-500 text-slate-950" : "text-slate-400 hover:text-white"
              }`}
            >
              Open Account
            </button>
          </div>

          <form onSubmit={handleSubmit} className="space-y-4">
            {mode === "register" && (
              <div>
                <label className="block text-xs font-medium text-slate-300 mb-1.5">Full Name</label>
                <input
                  type="text"
                  required
                  minLength={2}
                  value={fullName}
                  onChange={(e) => setFullName(e.target.value)}
                  placeholder="Ada Lovelace"
                  className="w-full rounded-lg bg-slate-950 border border-slate-800 px-3.5 py-2.5 text-sm text-white focus:outline-none focus:border-emerald-500"
                />
              </div>
            )}

            <div>
              <label className="block text-xs font-medium text-slate-300 mb-1.5">Email Address</label>
              <input
                type="email"
                required
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                placeholder="you@digibank.dev"
                className="w-full rounded-lg bg-slate-950 border border-slate-800 px-3.5 py-2.5 text-sm text-white focus:outline-none focus:border-emerald-500"
              />
            </div>

            <div>
              <label className="block text-xs font-medium text-slate-300 mb-1.5">Password</label>
              <input
                type="password"
                required
                minLength={8}
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                placeholder="Minimum 8 characters"
                className="w-full rounded-lg bg-slate-950 border border-slate-800 px-3.5 py-2.5 text-sm text-white focus:outline-none focus:border-emerald-500"
              />
            </div>

            {errorMessage && (
              <div className="rounded-lg bg-rose-500/10 border border-rose-500/30 px-3.5 py-2.5 text-xs text-rose-300">
                {errorMessage}
              </div>
            )}

            <button
              type="submit"
              disabled={submitting}
              className="w-full rounded-lg bg-emerald-500 hover:bg-emerald-400 disabled:opacity-50 text-slate-950 font-semibold py-2.5 text-sm transition flex items-center justify-center gap-2"
            >
              <Lock className="h-4 w-4" />
              {submitting ? "Authenticating..." : mode === "login" ? "Sign In Securely" : "Create Customer Identity"}
            </button>
          </form>

          <div className="mt-6 pt-5 border-t border-slate-800 space-y-2.5">
            <div className="flex items-center gap-1.5 text-xs font-medium text-slate-400">
              <Sparkles className="h-3.5 w-3.5 text-emerald-400" />
              <span>One-Click Seeded 90-Day Demo</span>
            </div>
            <div className="grid grid-cols-2 gap-2">
              <button
                type="button"
                disabled={submitting}
                onClick={() => void handleQuickDemo("CUSTOMER")}
                className="rounded-lg border border-emerald-500/40 bg-emerald-500/10 hover:bg-emerald-500/20 py-2 text-xs font-semibold text-emerald-300 transition"
              >
                Customer (Alice)
              </button>
              <button
                type="button"
                disabled={submitting}
                onClick={() => void handleQuickDemo("COMPLIANCE_OFFICER")}
                className="rounded-lg border border-amber-400/40 bg-amber-400/10 hover:bg-amber-400/20 py-2 text-xs font-semibold text-amber-300 transition"
              >
                Compliance Officer
              </button>
            </div>
          </div>
        </div>
        </div>
      </div>
    );
  }

  return (
    <div className="min-h-screen bg-slate-950 text-slate-100">
      <DemoNoticeBanner />
      <header className="border-b border-slate-800 bg-slate-900/60 backdrop-blur">
        <div className="max-w-6xl mx-auto px-6 h-16 flex items-center justify-between">
          <div className="flex items-center gap-3">
            <Landmark className="h-5 w-5 text-emerald-400" />
            <span className="font-semibold text-white">DigiBank</span>
            <span className="text-xs px-2 py-0.5 rounded-full bg-slate-800 text-slate-300 border border-slate-700">
              {user.role}
            </span>
            <span
              className={`text-[11px] px-2 py-0.5 rounded-full border ${
                sseConnected
                  ? "border-emerald-500/40 bg-emerald-500/10 text-emerald-300"
                  : "border-slate-700 bg-slate-900 text-slate-400"
              }`}
              title={lastEvent ? `Last event: ${lastEvent.eventType}` : "SSE stream status"}
            >
              {sseConnected ? "SSE Live" : "SSE Reconnecting"}
            </span>
          </div>

          <div className="flex items-center gap-3">
            {canAccessCompliance && (
              <div className="flex items-center gap-1 p-1 rounded-lg bg-slate-950 border border-slate-800">
                <button
                  type="button"
                  onClick={() => setActivePortal("CUSTOMER")}
                  className={`px-3 py-1 text-xs font-medium rounded-md transition ${
                    activePortal === "CUSTOMER" ? "bg-emerald-500 text-slate-950" : "text-slate-400 hover:text-white"
                  }`}
                >
                  Customer Portal
                </button>
                <button
                  type="button"
                  onClick={() => setActivePortal("COMPLIANCE")}
                  className={`px-3 py-1 text-xs font-medium rounded-md transition ${
                    activePortal === "COMPLIANCE" ? "bg-amber-400 text-slate-950" : "text-slate-400 hover:text-white"
                  }`}
                >
                  Compliance Workbench
                </button>
              </div>
            )}

            <span className="text-xs text-slate-400 hidden sm:inline">{user.email}</span>
            <button
              type="button"
              onClick={handleLogout}
              className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg border border-slate-700 hover:border-slate-500 text-xs text-slate-200"
            >
              <LogOut className="h-3.5 w-3.5" />
              Sign Out
            </button>
          </div>
        </div>
      </header>

      <main className="max-w-6xl mx-auto px-6 py-10 pb-24">
        {activePortal === "COMPLIANCE" && canAccessCompliance ? (
          <ComplianceWorkbench lastEvent={lastEvent} />
        ) : (
          <CustomerPortal />
        )}
      </main>
      <DemoSimulatorDrawer />
    </div>
  );
}
