import { useAuthStore, type UserProfile } from "../store/authStore";

export interface ApiErrorPayload {
  timestamp: string;
  status: number;
  error: string;
  message: string;
  correlationId: string;
  fieldErrors?: Record<string, string>;
}

export class ApiClientError extends Error {
  readonly status: number;
  readonly correlationId?: string;
  readonly fieldErrors?: Record<string, string>;

  constructor(message: string, status: number, correlationId?: string, fieldErrors?: Record<string, string>) {
    super(message);
    this.status = status;
    this.correlationId = correlationId;
    this.fieldErrors = fieldErrors;
  }
}

export interface AuthResponse {
  accessToken: string;
  expiresInSeconds: number;
  user: UserProfile;
}

const API_BASE = (import.meta.env.VITE_API_BASE_URL as string | undefined)?.replace(/\/$/, "") ?? "";

let refreshInFlight: Promise<string | null> | null = null;

export async function refreshAccessToken(): Promise<string | null> {
  if (refreshInFlight) {
    return refreshInFlight;
  }
  refreshInFlight = (async () => {
    try {
      const response = await fetch(`${API_BASE}/api/v1/auth/refresh`, {
        method: "POST",
        credentials: "include",
        headers: {
          "X-Correlation-Id": crypto.randomUUID(),
        },
      });
      if (!response.ok) {
        useAuthStore.getState().clearSession();
        return null;
      }
      const data = (await response.json()) as AuthResponse;
      useAuthStore.getState().setSession(data.accessToken, data.user);
      return data.accessToken;
    } catch {
      return null;
    } finally {
      refreshInFlight = null;
    }
  })();
  return refreshInFlight;
}

export async function apiFetch<T>(
  path: string,
  options: RequestInit & { skipAuthRefresh?: boolean } = {}
): Promise<T> {
  const { skipAuthRefresh, headers: customHeaders, ...rest } = options;
  const token = useAuthStore.getState().accessToken;
  const correlationId = crypto.randomUUID();

  const headers = new Headers(customHeaders);
  headers.set("X-Correlation-Id", correlationId);
  if (rest.body && !headers.has("Content-Type")) {
    headers.set("Content-Type", "application/json");
  }
  if (token) {
    headers.set("Authorization", `Bearer ${token}`);
  }

  let response = await fetch(`${API_BASE}${path}`, {
    ...rest,
    headers,
    credentials: "include",
  });

  if (response.status === 401 && !skipAuthRefresh) {
    const newToken = await refreshAccessToken();
    if (newToken) {
      headers.set("Authorization", `Bearer ${newToken}`);
      response = await fetch(`${API_BASE}${path}`, {
        ...rest,
        headers,
        credentials: "include",
      });
    }
  }

  if (!response.ok) {
    let payload: Partial<ApiErrorPayload> = {};
    try {
      payload = (await response.json()) as Partial<ApiErrorPayload>;
    } catch {
      // Non-JSON error body
    }
    throw new ApiClientError(
      payload.message ?? `Request failed (${response.status})`,
      response.status,
      payload.correlationId ?? response.headers.get("X-Correlation-Id") ?? correlationId,
      payload.fieldErrors
    );
  }

  if (response.status === 204) {
    return undefined as T;
  }
  return (await response.json()) as T;
}
