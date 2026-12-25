import assert from "node:assert/strict";
import { test } from "node:test";
import worker from "../src/index.ts";

class MemoryStatement {
  private values: unknown[] = [];
  private readonly db: MemoryD1;
  private readonly sql: string;
  constructor(db: MemoryD1, sql: string) { this.db = db; this.sql = sql; }
  bind(...values: unknown[]) { this.values = values; return this; }
  async run() {
    const [a, b, c, d] = this.values;
    if (this.sql.startsWith("INSERT OR IGNORE INTO installations")) {
      if (this.db.installations.size >= Number(this.values[4])) return { success: true };
      if (!this.db.installations.has(String(a))) this.db.installations.set(String(a), { installation_hash: String(a), provider_user_id: String(b), created_at: String(c), last_seen_at: String(d), provider_user_ready: 0 });
    } else if (this.sql.startsWith("UPDATE installations SET last_seen_at")) {
      const row = this.db.installations.get(String(b));
      if (row) row.last_seen_at = String(a);
    } else if (this.sql.startsWith("UPDATE installations SET provider_user_ready")) {
      const row = [...this.db.installations.values()].find((candidate) => candidate.provider_user_id === String(a));
      if (row) row.provider_user_ready = 1;
    } else if (this.sql.startsWith("INSERT INTO request_limits")) {
      const row = this.db.limits.get(String(a));
      this.db.limits.set(String(a), { window_id: Number(b), hits: row?.window_id === Number(b) ? row.hits + 1 : 1 });
    } else if (this.sql.startsWith("INSERT OR REPLACE INTO sync_tasks")) {
      this.db.syncTasks.set(`${String(a)}:${String(b)}`, {
        installation_hash: String(a), connection_id: String(b), task_id: String(c),
        web_form_id: this.values[3] == null ? null : String(this.values[3]),
        web_form_url: this.values[4] == null ? null : String(this.values[4]),
        created_at: String(this.values[5]),
      });
    } else if (this.sql.startsWith("UPDATE sync_tasks SET web_form_id")) {
      const key = `${String(c)}:${String(d)}`;
      const row = this.db.syncTasks.get(key);
      if (row) {
        row.web_form_id = a == null ? null : String(a);
        row.web_form_url = b == null ? null : String(b);
      }
    } else if (this.sql.startsWith("UPDATE sync_tasks SET web_form_url = NULL")) {
      const row = this.db.syncTasks.get(`${String(a)}:${String(b)}`);
      if (row) row.web_form_url = null;
    } else if (this.sql.startsWith("DELETE FROM sync_tasks WHERE installation_hash = ? AND connection_id = ?")) {
      this.db.syncTasks.delete(`${String(a)}:${String(b)}`);
    } else if (this.sql.startsWith("DELETE FROM sync_tasks WHERE installation_hash = ?")) {
      for (const [key, row] of this.db.syncTasks) if (row.installation_hash === String(a)) this.db.syncTasks.delete(key);
    } else if (this.sql.startsWith("DELETE FROM installations WHERE installation_hash = ?")) {
      this.db.installations.delete(String(a));
    }
    return { success: true };
  }
  async first<T>() {
    const [a, b] = this.values;
    if (this.sql.includes("FROM installations WHERE installation_hash")) return (this.db.installations.get(String(a)) ?? null) as T | null;
    if (this.sql.includes("FROM installations WHERE provider_user_id")) {
      return ([...this.db.installations.values()].find((row) => row.provider_user_id === String(a)) ?? null) as T | null;
    }
    if (this.sql.includes("FROM request_limits")) {
      const row = this.db.limits.get(String(a));
      return (row?.window_id === Number(b) ? { hits: row.hits } : null) as T | null;
    }
    if (this.sql.includes("FROM sync_tasks WHERE installation_hash = ? AND connection_id = ?")) {
      return (this.db.syncTasks.get(`${String(a)}:${String(b)}`) ?? null) as T | null;
    }
    return null;
  }
}

class MemoryD1 {
  installations = new Map<string, { installation_hash: string; provider_user_id: string; created_at: string; last_seen_at: string; provider_user_ready: number }>();
  limits = new Map<string, { window_id: number; hits: number }>();
  syncTasks = new Map<string, { installation_hash: string; connection_id: string; task_id: string; web_form_id: string | null; web_form_url: string | null; created_at: string }>();
  prepare(sql: string) { return new MemoryStatement(this, sql); }
  async batch(statements: MemoryStatement[]) {
    for (const statement of statements) await statement.run();
    return [];
  }
}

const baseEnv = () => ({
  DB: new MemoryD1(),
  FINAPI_ACCESS_BASE_URL: "https://sandbox.finapi.io",
  FINAPI_WEBFORM_BASE_URL: "https://webform-sandbox.finapi.io",
  FINAPI_CLIENT_ID: "sandbox-client",
  FINAPI_CLIENT_SECRET: "sandbox-secret",
  INSTALLATION_PEPPER: "a-test-only-pepper-with-more-than-thirty-two-characters",
  MAX_INSTALLATIONS: "1000",
  MAX_NEW_INSTALLATIONS_PER_MINUTE: "20",
});

test("requires an installation bearer token and answers health without provider credentials", async () => {
  const env = baseEnv();
  const health = await worker.fetch(new Request("https://api.test/health"), env as never, {} as never);
  assert.equal(health.status, 200);
  assert.deepEqual(await health.json(), { status: "ok", provider: "finAPI", environment: "sandbox.finapi.io" });

  const unauthorized = await worker.fetch(new Request("https://api.test/v1/banks"), env as never, {} as never);
  assert.equal(unauthorized.status, 401);
  assert.deepEqual(await unauthorized.json(), { error: "App-Schlüssel fehlt oder ist ungültig." });
});

test("rejects an untrusted Access API base URL before sending OAuth credentials", async () => {
  for (const baseUrl of ["http://sandbox.finapi.io", "https://attacker.example", "https://webform-sandbox.finapi.io", "https://sandbox.finapi.io.evil.example"]) {
    const env = baseEnv();
    env.FINAPI_ACCESS_BASE_URL = baseUrl;
    const originalFetch = globalThis.fetch;
    let calls = 0;
    globalThis.fetch = async () => {
      calls++;
      return Response.json({ access_token: "must-not-be-requested" });
    };
    try {
      const response = await worker.fetch(new Request("https://api.test/v1/banks", {
        headers: { Authorization: `Bearer ${"U".repeat(43)}`, "CF-Connecting-IP": "192.0.2.20" },
      }), env as never, {} as never);
      assert.equal(response.status, 503, baseUrl);
      assert.equal(calls, 0, baseUrl);
    } finally {
      globalThis.fetch = originalFetch;
    }
  }
});

test("provisions an isolated provider user and returns only supported target banks", async () => {
  const env = baseEnv();
  const originalFetch = globalThis.fetch;
  const providerCalls: Array<{ url: URL; method: string; authorization: string | null }> = [];
  globalThis.fetch = async (input, init) => {
    const url = new URL(input instanceof Request ? input.url : String(input));
    const method = init?.method ?? "GET";
    providerCalls.push({ url, method, authorization: new Headers(init?.headers).get("Authorization") });
    if (url.pathname === "/api/v2/oauth/token") {
      return Response.json({ access_token: new URLSearchParams(String(init?.body)).get("grant_type") === "client_credentials" ? "client-token" : "user-token" });
    }
    if (url.pathname === "/api/v2/users" && method === "POST") return Response.json({ id: "user" }, { status: 201 });
    if (url.pathname === "/api/v2/banks") {
      const search = url.searchParams.get("search");
      const item = search === "C24" ? { id: 24001, name: "C24 Bank GmbH" }
        : search === "comdirect" ? { id: 28001, name: "comdirect – eine Marke der Commerzbank" }
          : { id: 35001, name: "Trade Republic Bank GmbH" };
      return Response.json({ banks: [
        // Access V2 may include a repository interface that is currently disabled.
        { id: 999, name: `${search} unavailable`, bankInterfaces: [{ isAisSupported: false, aisCapabilities: { transactionsDownload: true } }] },
        // A top-level legacy flag is not sufficient evidence in an Access V2 response.
        { id: 998, name: `${search} legacy-only`, isAisSupported: true },
        { ...item, bankInterfaces: [{ isAisSupported: true }] },
      ] });
    }
    return Response.json({ error: "unexpected test route" }, { status: 500 });
  };

  try {
    const request = new Request("https://api.test/v1/banks", {
      headers: { Authorization: `Bearer ${"A".repeat(43)}`, "CF-Connecting-IP": "192.0.2.10" },
    });
    const response = await worker.fetch(request, env as never, {} as never);
    assert.equal(response.status, 200);
    assert.deepEqual(await response.json(), {
      banks: [
        { id: "24001", name: "C24" },
        { id: "28001", name: "comdirect" },
        { id: "35001", name: "Trade Republic" },
      ],
    }, JSON.stringify(providerCalls.map((call) => [call.url.toString(), call.method, call.authorization])));
    assert.equal(env.DB.installations.size, 1);
    assert.equal([...env.DB.installations.values()][0].provider_user_ready, 1);
    assert.ok(providerCalls.some((call) => call.url.pathname === "/api/v2/users" && call.authorization === "Bearer client-token"));
    assert.ok(providerCalls.filter((call) => call.url.pathname === "/api/v2/banks").every((call) => call.authorization === "Bearer user-token"));
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("starts the provider-hosted bank search without preselecting a bank", async () => {
  const env = baseEnv();
  const originalFetch = globalThis.fetch;
  let importPayload: Record<string, unknown> | undefined;
  globalThis.fetch = async (input, init) => {
    const url = new URL(input instanceof Request ? input.url : String(input));
    if (url.pathname === "/api/v2/oauth/token") {
      const grant = new URLSearchParams(String(init?.body)).get("grant_type");
      return Response.json({ access_token: grant === "client_credentials" ? "client-token" : "user-token" });
    }
    if (url.pathname === "/api/v2/users" && init?.method === "POST") return Response.json({ id: "user" }, { status: 201 });
    if (url.pathname === "/api/webForms/bankConnectionImport") {
      importPayload = JSON.parse(String(init?.body));
      return Response.json({ id: "search-session", url: "https://webform-sandbox.finapi.io/wf/search-session" }, { status: 201 });
    }
    return Response.json({ error: "unexpected test route" }, { status: 500 });
  };

  try {
    const response = await worker.fetch(new Request("https://api.test/v1/connections", {
      method: "POST",
      headers: { Authorization: `Bearer ${"S".repeat(43)}`, "CF-Connecting-IP": "192.0.2.12", "Content-Type": "application/json" },
      body: JSON.stringify({ accountTypes: ["CHECKING"] }),
    }), env as never, {} as never);
    assert.equal(response.status, 201);
    assert.deepEqual(await response.json(), {
      id: "search-session",
      authorizationUrl: "https://webform-sandbox.finapi.io/wf/search-session",
    });
    assert.ok(importPayload);
    assert.equal("bank" in importPayload!, false);
    assert.deepEqual(importPayload!.accountTypes, ["CHECKING"]);
    assert.equal(importPayload!.bankConnectionName, "KontoKlar – Bankverbindung");
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("rejects unknown bank account types before creating a provider consent", async () => {
  const env = baseEnv();
  const originalFetch = globalThis.fetch;
  let consentRequests = 0;
  globalThis.fetch = async (input, init) => {
    const url = new URL(input instanceof Request ? input.url : String(input));
    if (url.pathname === "/api/v2/oauth/token") {
      const grant = new URLSearchParams(String(init?.body)).get("grant_type");
      return Response.json({ access_token: grant === "client_credentials" ? "client-token" : "user-token" });
    }
    if (url.pathname === "/api/v2/users" && init?.method === "POST") return Response.json({ id: "user" }, { status: 201 });
    if (url.pathname === "/api/webForms/bankConnectionImport") consentRequests++;
    return Response.json({ error: "unexpected test route" }, { status: 500 });
  };
  try {
    const response = await worker.fetch(new Request("https://api.test/v1/connections", {
      method: "POST",
      headers: { Authorization: `Bearer ${"V".repeat(43)}`, "CF-Connecting-IP": "192.0.2.13", "Content-Type": "application/json" },
      body: JSON.stringify({ accountTypes: ["CHECKING", "PASSWORDS"] }),
    }), env as never, {} as never);
    assert.equal(response.status, 400);
    assert.equal(consentRequests, 0);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("rejects excess new installations before persisting their D1 identity", async () => {
  const env = baseEnv();
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async (input, init) => {
    const url = new URL(input instanceof Request ? input.url : String(input));
    if (url.pathname === "/api/v2/oauth/token") {
      const grant = new URLSearchParams(String(init?.body)).get("grant_type");
      return Response.json({ access_token: grant === "client_credentials" ? "client-token" : "user-token" });
    }
    if (url.pathname === "/api/v2/users" && init?.method === "POST") return Response.json({ id: "user" }, { status: 201 });
    if (url.pathname === "/api/v2/banks") return Response.json({ banks: [] });
    return Response.json({ error: "unexpected test route" }, { status: 500 });
  };
  try {
    const responses: number[] = [];
    for (let index = 0; index < 6; index++) {
      const response = await worker.fetch(new Request("https://api.test/v1/banks", {
        headers: { Authorization: `Bearer ${String.fromCharCode(65 + index).repeat(43)}`, "CF-Connecting-IP": "192.0.2.30" },
      }), env as never, {} as never);
      responses.push(response.status);
    }
    assert.deepEqual(responses, [200, 200, 200, 200, 200, 429]);
    assert.equal(env.DB.installations.size, 5);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("enforces a global installation ceiling across distinct source IPs", async () => {
  const env = baseEnv();
  env.MAX_INSTALLATIONS = "2";
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async (input, init) => {
    const url = new URL(input instanceof Request ? input.url : String(input));
    if (url.pathname === "/api/v2/oauth/token") {
      const grant = new URLSearchParams(String(init?.body)).get("grant_type");
      return Response.json({ access_token: grant === "client_credentials" ? "client-token" : "user-token" });
    }
    if (url.pathname === "/api/v2/users" && init?.method === "POST") return Response.json({ id: "user" }, { status: 201 });
    if (url.pathname === "/api/v2/banks") return Response.json({ banks: [] });
    return Response.json({ error: "unexpected test route" }, { status: 500 });
  };
  try {
    const responses: number[] = [];
    for (let index = 0; index < 3; index++) {
      responses.push((await worker.fetch(new Request("https://api.test/v1/banks", {
        headers: { Authorization: `Bearer ${String.fromCharCode(75 + index).repeat(43)}`, "CF-Connecting-IP": `192.0.2.${40 + index}` },
      }), env as never, {} as never)).status);
    }
    assert.deepEqual(responses, [200, 200, 429]);
    assert.equal(env.DB.installations.size, 2);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("enforces a shared new-installation rate limit across distinct source IPs", async () => {
  const env = baseEnv();
  env.MAX_NEW_INSTALLATIONS_PER_MINUTE = "2";
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async (input, init) => {
    const url = new URL(input instanceof Request ? input.url : String(input));
    if (url.pathname === "/api/v2/oauth/token") {
      const grant = new URLSearchParams(String(init?.body)).get("grant_type");
      return Response.json({ access_token: grant === "client_credentials" ? "client-token" : "user-token" });
    }
    if (url.pathname === "/api/v2/users" && init?.method === "POST") return Response.json({ id: "user" }, { status: 201 });
    if (url.pathname === "/api/v2/banks") return Response.json({ banks: [] });
    return Response.json({ error: "unexpected test route" }, { status: 500 });
  };
  try {
    const responses: number[] = [];
    for (let index = 0; index < 3; index++) {
      responses.push((await worker.fetch(new Request("https://api.test/v1/banks", {
        headers: { Authorization: `Bearer ${String.fromCharCode(81 + index).repeat(43)}`, "CF-Connecting-IP": `198.51.100.${40 + index}` },
      }), env as never, {} as never)).status);
    }
    assert.deepEqual(responses, [200, 200, 429]);
    assert.equal(env.DB.installations.size, 2);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("creates a provider-hosted bank consent and normalizes linked EUR transactions", async () => {
  const env = baseEnv();
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async (input, init) => {
    const url = new URL(input instanceof Request ? input.url : String(input));
    if (url.pathname === "/api/v2/oauth/token") {
      const grant = new URLSearchParams(String(init?.body)).get("grant_type");
      return Response.json({ access_token: grant === "client_credentials" ? "client-token" : "user-token" });
    }
    if (url.pathname === "/api/v2/users" && init?.method === "POST") return Response.json({ id: "user" }, { status: 201 });
    if (url.pathname === "/api/v2/banks") return Response.json({ banks: [{ id: 24001, name: "C24", bankInterfaces: [{ isAisSupported: true }] }] });
    if (url.pathname === "/api/webForms/bankConnectionImport") {
      const payload = JSON.parse(String(init?.body));
      assert.equal(payload.bank.id, 24001);
      assert.deepEqual(payload.accountTypes, ["CHECKING", "SAVINGS", "CREDIT_CARD", "SECURITY"]);
      assert.equal(payload.skipBalancesDownload, false);
      assert.equal(payload.skipPositionsDownload, false);
      return Response.json({ id: "session-1", url: "https://webform-sandbox.finapi.io/wf/session-1" }, { status: 201 });
    }
    if (url.pathname === "/api/v2/bankConnections") {
      return Response.json({ bankConnections: [{ id: 987, bank: { name: "C24" }, updateStatus: "READY" }] });
    }
    if (url.pathname === "/api/v2/accounts") {
      assert.equal(url.searchParams.get("bankConnectionIds"), "987");
      return Response.json({ accounts: [
        { id: 77, iban: "DE02120300000000202051", accountType: "Checking", accountName: "C24 Giro", accountCurrency: "EUR", balance: 1250.5, balanceDate: "2026-09-16" },
        { id: 88, accountType: "SECURITY", accountName: "TR Depot", accountCurrency: "EUR", balance: 503.25 },
      ] });
    }
    if (url.pathname === "/api/v2/transactions") {
      return Response.json({ transactions: [{ id: 456, accountId: 77, amount: -12.34, currency: "EUR", bankBookingDate: "2026-09-15 12:30:00", counterpartName: "Stadtwerke", purpose: "Abschlag", endToEndId: "ref-1" }] });
    }
    if (url.pathname === "/api/v2/securities") {
      assert.equal(url.searchParams.get("accountIds"), "88");
      return Response.json({ securities: [{ id: 900, accountId: 88, name: "ETF Muster", isin: "IE00TEST1234", quantityNominal: 2.5, quantityNominalType: "PIECE", quote: 100.25, quoteCurrency: "EUR", quoteType: "ACTUAL", marketValue: 250.625, marketValueCurrency: "EUR", profitOrLoss: 12.3, quoteDate: "2026-09-15" }] });
    }
    return Response.json({ error: "unexpected test route" }, { status: 500 });
  };

  try {
    const headers = { Authorization: `Bearer ${"B".repeat(43)}`, "CF-Connecting-IP": "192.0.2.11" };
    const consent = await worker.fetch(new Request("https://api.test/v1/connections", {
      method: "POST", headers: { ...headers, "Content-Type": "application/json" },
      body: JSON.stringify({ bankId: "24001", accountTypes: ["CHECKING", "SAVINGS", "CREDIT_CARD", "SECURITY"] }),
    }), env as never, {} as never);
    assert.equal(consent.status, 201);
    assert.deepEqual(await consent.json(), { id: "session-1", authorizationUrl: "https://webform-sandbox.finapi.io/wf/session-1" });

    const snapshot = await worker.fetch(new Request("https://api.test/v1/connections/987", { headers }), env as never, {} as never);
    assert.equal(snapshot.status, 200);
    assert.deepEqual(await snapshot.json(), {
      id: "987", bankName: "C24", status: "READY",
      accounts: [
        { id: "77", type: "Checking", name: "C24 Giro", currency: "EUR", balanceMinor: 125050, asOfDate: "2026-09-16" },
        { id: "88", type: "SECURITY", name: "TR Depot", currency: "EUR", balanceMinor: 50325, asOfDate: "" },
      ],
      transactions: [{ id: "77:456", accountIban: "DE02120300000000202051", date: "2026-09-15", counterparty: "Stadtwerke", description: "Abschlag", amountCents: -1234, reference: "ref-1" }],
      securities: [{ id: "900", accountId: "88", connectionId: "987", name: "ETF Muster", isin: "IE00TEST1234", wkn: "", quantityNominal: 2.5, quantityType: "PIECE", quoteType: "ACTUAL", quoteMinor: 10025, quoteCurrency: "EUR", marketValueMinor: 25063, marketValueCurrency: "EUR", profitOrLossMinor: 1230, quoteDate: "2026-09-15" }],
    });
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("fetches transaction pages beyond the former five-page cutoff", async () => {
  const env = baseEnv();
  const originalFetch = globalThis.fetch;
  const requestedPages: number[] = [];
  globalThis.fetch = async (input, init) => {
    const url = new URL(input instanceof Request ? input.url : String(input));
    if (url.pathname === "/api/v2/oauth/token") {
      const grant = new URLSearchParams(String(init?.body)).get("grant_type");
      return Response.json({ access_token: grant === "client_credentials" ? "client-token" : "user-token" });
    }
    if (url.pathname === "/api/v2/users" && init?.method === "POST") return Response.json({ id: "user" }, { status: 201 });
    if (url.pathname === "/api/v2/bankConnections") return Response.json({ bankConnections: [{ id: 987, bank: { name: "C24" }, updateStatus: "READY" }] });
    if (url.pathname === "/api/v2/accounts") {
      assert.equal(url.searchParams.has("page"), false);
      assert.equal(url.searchParams.has("perPage"), false);
      return Response.json({ accounts: [{ id: 77, currency: "EUR" }] });
    }
    if (url.pathname === "/api/v2/transactions") {
      const page = Number(url.searchParams.get("page"));
      requestedPages.push(page);
      const transactions = page < 6
        ? Array.from({ length: 100 }, (_, index) => ({ id: `${page}-${index}`, accountId: 77, amount: 1, currency: "EUR", bankBookingDate: "2026-09-16", purpose: "x".repeat(1_000) }))
        : [{ id: "last", accountId: 77, amount: 1, currency: "EUR", bankBookingDate: "2026-09-16" }];
      return Response.json({ transactions, paging: { page, perPage: 100, pageCount: 6, totalCount: 501 } });
    }
    return Response.json({ error: "unexpected test route" }, { status: 500 });
  };
  try {
    const response = await worker.fetch(new Request("https://api.test/v1/connections/987", {
      headers: { Authorization: `Bearer ${"V".repeat(43)}`, "CF-Connecting-IP": "192.0.2.21" },
    }), env as never, {} as never);
    assert.equal(response.status, 200);
    const snapshot = await response.json() as { transactions: unknown[] };
    assert.equal(snapshot.transactions.length, 501);
    assert.deepEqual(requestedPages, [1, 2, 3, 4, 5, 6]);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("does not return a successful partial snapshot when transaction paging reaches its safety cap", async () => {
  const env = baseEnv();
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async (input, init) => {
    const url = new URL(input instanceof Request ? input.url : String(input));
    if (url.pathname === "/api/v2/oauth/token") {
      const grant = new URLSearchParams(String(init?.body)).get("grant_type");
      return Response.json({ access_token: grant === "client_credentials" ? "client-token" : "user-token" });
    }
    if (url.pathname === "/api/v2/users" && init?.method === "POST") return Response.json({ id: "user" }, { status: 201 });
    if (url.pathname === "/api/v2/bankConnections") return Response.json({ bankConnections: [{ id: 987, bank: { name: "C24" }, updateStatus: "READY" }] });
    if (url.pathname === "/api/v2/accounts") return Response.json({ accounts: [{ id: 77, currency: "EUR" }] });
    if (url.pathname === "/api/v2/transactions") return Response.json({ transactions: Array.from({ length: 100 }, (_, index) => ({ id: String(index), accountId: 77, amount: 1, currency: "EUR", bankBookingDate: "2026-09-16" })), paging: { page: Number(url.searchParams.get("page")), perPage: 100, pageCount: 51, totalCount: 5001 } });
    return Response.json({ error: "unexpected test route" }, { status: 500 });
  };
  try {
    const response = await worker.fetch(new Request("https://api.test/v1/connections/987", {
      headers: { Authorization: `Bearer ${"W".repeat(43)}`, "CF-Connecting-IP": "192.0.2.22" },
    }), env as never, {} as never);
    assert.equal(response.status, 502);
    assert.deepEqual(await response.json(), { error: "Der Abruf der Umsätze hat das sichere Seitenlimit erreicht. Bitte erneut synchronisieren." });
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("runs an explicit user-present sync with PSU metadata and returns the refreshed snapshot", async () => {
  const env = baseEnv();
  const originalFetch = globalThis.fetch;
  const calls: Array<{ url: URL; headers: Headers }> = [];
  globalThis.fetch = async (input, init) => {
    const url = new URL(input instanceof Request ? input.url : String(input));
    const headers = new Headers(init?.headers);
    calls.push({ url, headers });
    if (url.pathname === "/api/v2/oauth/token") {
      const grant = new URLSearchParams(String(init?.body)).get("grant_type");
      return Response.json({ access_token: grant === "client_credentials" ? "client-token" : "user-token" });
    }
    if (url.pathname === "/api/v2/users" && init?.method === "POST") return Response.json({ id: "user" }, { status: 201 });
    if (url.pathname === "/api/v2/bankConnections") return Response.json({ bankConnections: [{ id: 987, bank: { name: "C24" }, updateStatus: "READY" }] });
    if (url.pathname === "/api/tasks/backgroundUpdate" && init?.method === "POST") {
      assert.deepEqual(JSON.parse(String(init.body)), { bankConnectionIds: [987], importNewAccountsMode: "CONDITIONAL" });
      assert.equal(headers.get("PSU-IP-Address"), "192.0.2.12");
      assert.equal(headers.get("PSU-Device-OS"), "Android");
      assert.equal(headers.get("PSU-User-Agent"), "KontoKlar test");
      return Response.json({ id: "task-1", status: "COMPLETED" }, { status: 201 });
    }
    if (url.pathname === "/api/v2/accounts") return Response.json({ accounts: [{ id: 77, iban: "DE02120300000000202051", currency: "EUR" }] });
    if (url.pathname === "/api/v2/transactions") return Response.json({ transactions: [{ id: 456, accountId: 77, amount: 3.21, currency: "EUR", bankBookingDate: "2026-09-16 08:00:00", counterpartName: "Arbeitgeber", purpose: "Gehalt" }] });
    return Response.json({ error: "unexpected test route" }, { status: 500 });
  };

  try {
    const response = await worker.fetch(new Request("https://api.test/v1/connections/987/sync", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${"C".repeat(43)}`,
        "CF-Connecting-IP": "192.0.2.12",
        "User-Agent": "KontoKlar test",
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ deviceOs: "Android" }),
    }), env as never, {} as never);
    assert.equal(response.status, 200);
    assert.deepEqual(await response.json(), {
      status: "COMPLETED",
      snapshot: {
        id: "987", bankName: "C24", status: "READY",
        accounts: [{ id: "77", type: "Unknown", name: "Unknown", currency: "EUR", balanceMinor: null, asOfDate: "" }],
        transactions: [{ id: "77:456", accountIban: "DE02120300000000202051", date: "2026-09-16", counterparty: "Arbeitgeber", description: "Gehalt", amountCents: 321, reference: "" }],
        securities: [],
      },
    });
    assert.equal(env.DB.syncTasks.size, 0);
    assert.ok(calls.filter((call) => call.url.pathname !== "/api/v2/oauth/token")
      .every((call) => call.headers.get("Authorization")?.startsWith("Bearer ")));
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("deletes the finAPI bank profile and server-side installation data on request", async () => {
  const env = baseEnv();
  const originalFetch = globalThis.fetch;
  const deletedPaths: string[] = [];
  globalThis.fetch = async (input, init) => {
    const url = new URL(input instanceof Request ? input.url : String(input));
    if (url.pathname === "/api/v2/oauth/token") {
      const grant = new URLSearchParams(String(init?.body)).get("grant_type");
      return Response.json({ access_token: grant === "client_credentials" ? "client-token" : "user-token" });
    }
    if (url.pathname === "/api/v2/users" && init?.method === "POST") return Response.json({ id: "user" }, { status: 201 });
    if (url.pathname === "/api/v2/bankConnections" && init?.method === "GET") return Response.json({ bankConnections: [] });
    if (url.pathname === "/api/v2/bankConnections" && init?.method === "DELETE") {
      deletedPaths.push(url.pathname);
      return new Response(null, { status: 204 });
    }
    if (url.pathname === "/api/v2/users" && init?.method === "DELETE") {
      deletedPaths.push(url.pathname);
      return new Response(null, { status: 204 });
    }
    return Response.json({ error: "unexpected test route" }, { status: 500 });
  };

  try {
    const headers = { Authorization: `Bearer ${"D".repeat(43)}`, "CF-Connecting-IP": "192.0.2.13" };
    await worker.fetch(new Request("https://api.test/v1/connections", { headers }), env as never, {} as never);
    const response = await worker.fetch(new Request("https://api.test/v1/profile", { method: "DELETE", headers }), env as never, {} as never);
    assert.equal(response.status, 204);
    assert.deepEqual(deletedPaths, ["/api/v2/bankConnections", "/api/v2/users"]);
    assert.equal(env.DB.installations.size, 0);
    assert.equal(env.DB.syncTasks.size, 0);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("deletes the installation without contacting finAPI when no provider user exists", async () => {
  const env = baseEnv();
  const originalFetch = globalThis.fetch;
  let providerCalls = 0;
  globalThis.fetch = async () => { providerCalls++; return Response.json({}, { status: 500 }); };
  try {
    const response = await worker.fetch(new Request("https://api.test/v1/profile", {
      method: "DELETE",
      headers: { Authorization: `Bearer ${"E".repeat(43)}`, "CF-Connecting-IP": "192.0.2.14" },
    }), env as never, {} as never);
    assert.equal(response.status, 204);
    assert.equal(providerCalls, 0);
    assert.equal(env.DB.installations.size, 0);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

/** An account with invented rows. Later pages answer first. [large] may change or refuse the answers to large pages. */
async function snapshotFrom(bookings: number, large?: (answer: Response, page: number, kind: string) => Response | Promise<Response>, securities = 130) {
  const originalFetch = globalThis.fetch;
  const requests: string[] = [];
  const open: Record<string, number> = { transactions: 0, securities: 0 };
  const errorBodies: Response[] = [];
  let mostOpen = 0;
  globalThis.fetch = async (input, init) => {
    const url = new URL(input instanceof Request ? input.url : String(input));
    if (url.pathname === "/api/v2/oauth/token") return Response.json({ access_token: "token" });
    if (url.pathname === "/api/v2/users" && init?.method === "POST") return Response.json({ id: "user" }, { status: 201 });
    if (url.pathname === "/api/v2/bankConnections") return Response.json({ bankConnections: [{ id: 987, bank: { name: "C24" }, updateStatus: "READY" }] });
    if (url.pathname === "/api/v2/accounts") return Response.json({ accounts: [{ id: 77, accountCurrency: "EUR" }, { id: 88, accountType: "SECURITY", accountCurrency: "EUR" }] });
    const kind = url.pathname.split("/").at(-1)!;
    const page = Number(url.searchParams.get("page"));
    const perPage = Number(url.searchParams.get("perPage"));
    requests.push(`${kind} ${page}/${perPage}`);
    if (perPage === 100) {
      assert.deepEqual(open, { transactions: 0, securities: 0 }, "small pages start alone");
      assert.ok(errorBodies.every((error) => error.bodyUsed), "refused answers are closed");
    }
    open[kind]++;
    mostOpen = Math.max(mostOpen, open[kind]);
    await new Promise((resolve) => setTimeout(resolve, perPage === 500 ? 12 - page : 0));
    open[kind]--;
    const total = kind === "transactions" ? bookings : securities;
    const rows = Array.from({ length: Math.max(0, Math.min(perPage, total - (page - 1) * perPage)) }, (_, index) => {
      const id = (page - 1) * perPage + index;
      return kind === "transactions"
        ? { id, accountId: 77, amount: id % 9 ? id / 100 : 0, currency: id % 50 ? "EUR" : "USD", bankBookingDate: "2026-09-16", purpose: `Zahlung ${id}` }
        : { id, accountId: 88, name: `Papier ${id}` };
    });
    const answer = Response.json({ [kind]: rows, paging: { page, perPage, pageCount: Math.max(1, Math.ceil(total / perPage)), totalCount: total } });
    const given = perPage === 500 && large ? await large(answer, page, kind) : answer;
    if (!given.ok) errorBodies.push(given);
    return given;
  };
  try {
    const response = await worker.fetch(new Request("https://api.test/v1/connections/987", {
      headers: { Authorization: `Bearer ${"Y".repeat(43)}`, "CF-Connecting-IP": "192.0.2.50" },
    }), baseEnv() as never, {} as never);
    return { status: response.status, body: await response.text(), requests, mostOpen };
  } finally {
    globalThis.fetch = originalFetch;
  }
}

const refused = () => new Response("refused", { status: 400 });

async function changed(answer: Response, change: (paging: Record<string, unknown>, rows: Array<Record<string, unknown>>) => void) {
  const data = await answer.json() as { transactions: Array<Record<string, unknown>>; securities: Array<Record<string, unknown>>; paging: Record<string, unknown> };
  change(data.paging, data.transactions ?? data.securities);
  return Response.json(data);
}

test("large pages give the same snapshot as small ones", async () => {
  for (const bookings of [0, 1, 499, 500, 501, 1_000, 1_501, 4_999, 5_000]) {
    const fast = await snapshotFrom(bookings);
    const slow = await snapshotFrom(bookings, refused);
    assert.equal(fast.status, 200);
    assert.equal(fast.body, slow.body, `${bookings} bookings`);
    assert.ok(fast.requests.every((request) => request.endsWith("/500")), `${bookings} bookings: ${fast.requests}`);
    assert.ok(slow.requests.includes("transactions 1/100"));
    assert.ok(fast.mostOpen <= 3, `${fast.mostOpen} requests at once`);
  }
});

test("anything unexpected in large pages leads back to small pages", async () => {
  const expected = await snapshotFrom(1_200, refused, 1_200);
  const oddities: Record<string, (answer: Response, page: number) => Response | Promise<Response>> = {
    "too many requests": () => new Response("slow down", { status: 429 }),
    "one page fails": (answer, page) => page === 2 ? new Response("busy", { status: 503 }) : answer,
    "connection drops": (answer, page) => { if (page === 3) throw new TypeError("dropped"); return answer; },
    "no JSON": () => new Response("<html>"),
    "no paging": (answer) => changed(answer, (paging) => { delete paging.pageCount; delete paging.totalCount; }),
    "no total": (answer) => changed(answer, (paging) => { delete paging.totalCount; }),
    "odd page count": (answer) => changed(answer, (paging) => { paging.pageCount = 1.5; }),
    "too few pages": (answer) => changed(answer, (paging) => { paging.pageCount = 1; }),
    "smaller pages than asked for": (answer) => changed(answer, (_, rows) => { rows.splice(100); }),
    "a new booking in between": (answer, page) => changed(answer, (paging) => { if (page === 3) paging.totalCount = 1_201; }),
    "the same booking twice": (answer, page) => changed(answer, (_, rows) => { if (page === 2) rows[0].id = 0; }),
    "one booking too many": (answer, page) => changed(answer, (_, rows) => { if (page === 2) rows.push({ ...rows[0] }); }),
  };
  for (const [name, large] of Object.entries(oddities)) {
    for (const list of ["transactions", "securities"]) {
      const actual = await snapshotFrom(1_200, (answer, page, kind) => kind === list ? large(answer, page) : answer, 1_200);
      assert.equal(actual.status, 200, `${name}, ${list}`);
      assert.equal(actual.body, expected.body, `${name}, ${list}`);
      assert.deepEqual(actual.requests.filter((request) => request.endsWith("/100")), Array.from({ length: 12 }, (_, index) => `${list} ${index + 1}/100`), `${name}, ${list}`);
    }
  }
});

test("more bookings than allowed are still refused", async () => {
  const actual = await snapshotFrom(5_001);
  assert.equal(actual.status, 502);
  assert.deepEqual(JSON.parse(actual.body), { error: "Der Abruf der Umsätze hat das sichere Seitenlimit erreicht. Bitte erneut synchronisieren." });
});
