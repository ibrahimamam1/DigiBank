import { useEffect, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { useAuthStore } from "../store/authStore";
import type { DomainEventEnvelope } from "../types/banking";

const API_BASE = (import.meta.env.VITE_API_BASE_URL as string | undefined)?.replace(/\/$/, "") ?? "";

/**
 * Connects to authenticated SSE stream via fetch ReadableStream (preserving Bearer JWT header)
 * and invalidates matching TanStack Query caches on real-time domain events.
 */
export function useBankingEvents() {
  const accessToken = useAuthStore((s) => s.accessToken);
  const queryClient = useQueryClient();
  const [streamConnected, setStreamConnected] = useState(false);
  const [lastEvent, setLastEvent] = useState<DomainEventEnvelope | null>(null);

  useEffect(() => {
    if (!accessToken) {
      return;
    }

    const abortController = new AbortController();
    let reconnectTimer: number | undefined;

    async function connect() {
      try {
        const response = await fetch(`${API_BASE}/api/v1/events/stream`, {
          method: "GET",
          headers: {
            Authorization: `Bearer ${accessToken}`,
            Accept: "text/event-stream",
          },
          credentials: "include",
          signal: abortController.signal,
        });

        if (!response.ok || !response.body) {
          setStreamConnected(false);
          return;
        }

        setStreamConnected(true);
        const reader = response.body.getReader();
        const decoder = new TextDecoder();
        let buffer = "";

        while (true) {
          const { done, value } = await reader.read();
          if (done) {
            break;
          }
          buffer += decoder.decode(value, { stream: true });
          const frames = buffer.split("\n\n");
          buffer = frames.pop() ?? "";

          for (const frame of frames) {
            const lines = frame.split("\n");
            let eventName = "message";
            const dataParts: string[] = [];
            for (const line of lines) {
              if (line.startsWith("event:")) {
                eventName = line.slice(6).trim();
              } else if (line.startsWith("data:")) {
                dataParts.push(line.slice(5).trim());
              }
            }
            const rawData = dataParts.join("\n");
            if (eventName === "domain-event" && rawData) {
              try {
                const parsed = JSON.parse(rawData) as DomainEventEnvelope;
                setLastEvent(parsed);
                void queryClient.invalidateQueries({ queryKey: ["accounts"] });
                void queryClient.invalidateQueries({ queryKey: ["ledger"] });
                void queryClient.invalidateQueries({ queryKey: ["transfers"] });
                if (
                  parsed.eventType === "ComplianceCaseCreated" ||
                  parsed.eventType === "ComplianceCaseResolved" ||
                  parsed.eventType === "TransferHeld"
                ) {
                  void queryClient.invalidateQueries({ queryKey: ["compliance-cases"] });
                }
              } catch {
                // Ignore non-JSON frames
              }
            }
          }
        }
      } catch {
        // Connection aborted or dropped
      } finally {
        setStreamConnected(false);
        if (!abortController.signal.aborted) {
          reconnectTimer = window.setTimeout(() => {
            void connect();
          }, 3_000);
        }
      }
    }

    void connect();

    return () => {
      abortController.abort();
      if (reconnectTimer !== undefined) {
        window.clearTimeout(reconnectTimer);
      }
    };
  }, [accessToken, queryClient]);

  return { connected: Boolean(accessToken) && streamConnected, lastEvent };
}
