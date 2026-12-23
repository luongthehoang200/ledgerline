// The page plays three people, each with their own key. These keys only exist in the local demo.
const KEYS = { ben: "sk_test_ben", scam: "sk_test_scam", ana: "wk_test_ana" };
export type Who = keyof typeof KEYS;

export type Payment = {
  id: string; merchant_id: string; amount: number; status: string;
  last_error: string | null; agent_token_id: string | null; created_at: string;
};
export type AgentPayment = { id: string; status: string; proof?: string };
export type Token = {
  id: string; max_amount: number; used: number; ask_me_above: number | null; revoked_at: string | null;
};
export type Attempt = { token_id: string; payment_intent: string; amount: number; shop: string; decision: string; created_at: string };
export type Event = { id: string; type: string; delivery: string | null; attempts: number; last_result: string | null };
export type Difference = { reference: string | null; problem: string };

export class ApiError extends Error {
  constructor(readonly status: number, readonly body: any) {
    super(body?.error?.message ?? `HTTP ${status}`);
  }
}

export async function request<T>(method: string, path: string, options: {
  key?: string; body?: unknown; headers?: Record<string, string>;
} = {}): Promise<T> {
  const response = await fetch(path, {
    method,
    headers: {
      ...(options.key && { Authorization: `Bearer ${options.key}` }),
      ...(options.body !== undefined && { "Content-Type": "application/json" }),
      ...options.headers,
    },
    body: options.body === undefined ? undefined : JSON.stringify(options.body),
  });
  const text = await response.text();
  const body = text ? JSON.parse(text) : null;
  if (!response.ok) throw new ApiError(response.status, body);
  return body as T;
}

export const as = (who: Who) => ({
  get: <T,>(path: string) => request<T>("GET", path, { key: KEYS[who] }),
  post: <T,>(path: string, body?: unknown, headers?: Record<string, string>) =>
    request<T>("POST", path, { key: KEYS[who], body, headers }),
});

export const agentPay = (agentKey: string, id: string) =>
  request<AgentPayment>("POST", `/agent/v1/payment_intents/${id}/pay`, { key: agentKey });
