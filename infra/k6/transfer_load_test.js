import http from "k6/http";
import { check, sleep } from "k6";
import { Counter, Trend } from "k6/metrics";

export const options = {
  scenarios: {
    transfer_burst: {
      executor: "constant-arrival-rate",
      rate: 20,
      timeUnit: "1s",
      duration: "15s",
      preAllocatedVUs: 20,
      maxVUs: 40,
    },
  },
  thresholds: {
    checks: ["rate==1.0"],
    http_req_failed: ["rate<0.01"],
    http_req_duration: ["p(95)<2000"],
  },
};

const BASE_URL = __ENV.DIGIBANK_BASE_URL || "http://localhost:8080";
const postedCounter = new Counter("digibank_k6_posted");
const transferDuration = new Trend("digibank_k6_transfer_ms");

function uuidv4() {
  return "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx".replace(/[xy]/g, (c) => {
    const r = (Math.random() * 16) | 0;
    const v = c === "x" ? r : (r & 0x3) | 0x8;
    return v.toString(16);
  });
}

export function setup() {
  const loginRes = http.post(
    `${BASE_URL}/api/v1/demo/switch-role`,
    JSON.stringify({ role: "CUSTOMER" }),
    { headers: { "Content-Type": "application/json" } }
  );
  check(loginRes, { "demo login 200": (r) => r.status === 200 });
  const token = loginRes.json("accessToken");

  const ctxRes = http.get(`${BASE_URL}/api/v1/demo/context`);
  check(ctxRes, { "demo context 200": (r) => r.status === 200 });

  const officerRes = http.post(
    `${BASE_URL}/api/v1/demo/switch-role`,
    JSON.stringify({ role: "COMPLIANCE_OFFICER" }),
    { headers: { "Content-Type": "application/json" } }
  );
  const officerToken = officerRes.json("accessToken");

  return {
    token,
    officerToken,
    sourceAccountId: ctxRes.json("aliceCheckingId"),
    bobAccountNumber: ctxRes.json("bobCheckingNumber"),
  };
}

export default function (data) {
  const payload = JSON.stringify({
    sourceAccountId: data.sourceAccountId,
    recipientAccountNumber: data.bobAccountNumber,
    amountMinor: 100,
    currency: "USD",
    category: "DINING",
    description: "k6 throughput transfer",
    deviceIpMismatch: false,
  });

  const res = http.post(`${BASE_URL}/api/v1/transfers`, payload, {
    headers: {
      Authorization: `Bearer ${data.token}`,
      "Content-Type": "application/json",
      "Idempotency-Key": uuidv4(),
    },
  });

  transferDuration.add(res.timings.duration);
  const ok = check(res, {
    "status 201": (r) => r.status === 201,
  });
  if (ok && res.json("status") === "POSTED") {
    postedCounter.add(1);
  }
  sleep(0.05);
}

export function teardown(data) {
  const reconRes = http.post(`${BASE_URL}/api/v1/compliance/reconciliation/run`, null, {
    headers: { Authorization: `Bearer ${data.officerToken}` },
  });
  check(reconRes, {
    "reconciliation HEALTHY after load": (r) => r.status === 200 && r.json("status") === "HEALTHY",
  });
}
