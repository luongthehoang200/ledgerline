import { useCallback, useEffect, useState } from "react";
import {
  agentPay, ApiError, as, request,
  type Attempt, type Difference, type Event, type Payment, type Token,
} from "./api";

type State = {
  payments: Payment[]; balance: number; events: Event[]; token: Token; attempts: Attempt[];
  server: { up: boolean; events_handled: number }; differences: Difference[];
};
type Result = { tone: "good" | "bad" | "wait"; text: string };

const ben = as("ben");
const ana = as("ana");
const dollars = (cents: number) =>
  (cents / 100).toLocaleString("en-US", { style: "currency", currency: "USD" });
const words = (code: string) => {
  const text = code.replaceAll("_", " ").toLowerCase();
  return text[0].toUpperCase() + text.slice(1);
};

async function load(): Promise<State> {
  const [payments, balance, events, tokens, attempts, server, differences] = await Promise.all([
    ben.get<Payment[]>("/v1/payment_intents"),
    ben.get<{ amount: number }>("/v1/balance"),
    ben.get<Event[]>("/v1/events"),
    ana.get<Token[]>("/wallet/v1/agent_tokens"),
    ana.get<Attempt[]>("/wallet/v1/agent_attempts"),
    request<State["server"]>("GET", "/demo/bens_server"),
    request<Difference[]>("GET", "/demo/reconciliation"),
  ]);
  return { payments, balance: balance.amount, events, token: tokens[0], attempts, server, differences };
}

const newPayment = (shop: "ben" | "scam", amount: number) =>
  as(shop).post<Payment>("/v1/payment_intents", { amount, currency: "usd" });

async function customerPays(card: string): Promise<Result> {
  const { id } = await newPayment("ben", 5000);
  const paid = await ben.post<Payment>(`/v1/payment_intents/${id}/confirm`, { payment_method: card });
  if (paid.status === "PROCESSING") {
    return { tone: "wait", text: "The bank charged the card, but its reply got lost. We don't guess: within about 15 seconds we ask again using the same reference, and the payment finishes without a second charge." };
  }
  return paid.status === "SUCCEEDED"
    ? { tone: "good", text: "Paid $50.00. Ben gets $48.25 and the fee is $1.75." }
    : { tone: "bad", text: "The bank declined the card. No money moved." };
}

async function sameRequestTwentyTimes(): Promise<Result> {
  const { id } = await newPayment("ben", 5000);
  const key = crypto.randomUUID();
  const replies = await Promise.allSettled(Array.from({ length: 20 }, () =>
    ben.post(`/v1/payment_intents/${id}/confirm`, { payment_method: "pm_card_ok" }, { "Idempotency-Key": key })));
  const answered = replies.filter((reply) => reply.status === "fulfilled").length;
  return { tone: "good", text: `Sent the same payment 20 times at once. Charged once: ${answered} got the result, and ${20 - answered} were told it was still running.` };
}

export function App() {
  const [state, setState] = useState<State>();
  const [offline, setOffline] = useState(false);
  const [result, setResult] = useState<Result>();
  const [busy, setBusy] = useState(false);

  const refresh = useCallback(async () => {
    try {
      setState(await load());
      setOffline(false);
    } catch {
      setOffline(true);
    }
  }, []);

  useEffect(() => {
    refresh();
    const timer = setInterval(refresh, 1500);
    return () => clearInterval(timer);
  }, [refresh]);

  const run = (action: () => Promise<Result>) => async () => {
    setBusy(true);
    try {
      setResult(await action());
    } catch (error) {
      setResult({ tone: "bad", text: error instanceof Error ? error.message : String(error) });
    }
    await refresh();
    setBusy(false);
  };

  const token = state?.token;
  // A token's secret is shown only once, so remember it in this tab. The demo starts with a known one.
  const agentKey = (token && sessionStorage.getItem(token.id)) ?? "agt_test_ana";

  const agentBuys = (shop: "ben" | "scam", amount: number) => run(async () => {
    const { id } = await newPayment(shop, amount);
    try {
      const { status } = await agentPay(agentKey, id);
      return status === "REQUIRES_ACTION"
        ? { tone: "wait", text: `The agent wants to spend ${dollars(amount)}. That is above $40, so it waits for Ana to approve it below.` }
        : { tone: "good", text: `The agent paid ${dollars(amount)} by itself, within Ana's limits.` };
    } catch (error) {
      if (error instanceof ApiError && error.status === 403) {
        return { tone: "bad", text: `Blocked. ${error.message} The bank was never asked.` };
      }
      throw error;
    }
  });

  const agentBuysReport = run(async () => {
    const asked = await request("GET", "/demo/report").catch((error: ApiError) => error);
    if (!(asked instanceof ApiError) || asked.status !== 402) throw new Error("Expected 402 Payment Required.");
    const { proof } = await agentPay(agentKey, asked.body.payment_intent);
    const report = await request<{ title: string }>("GET", "/demo/report", { headers: { "Payment-Proof": proof ?? "" } });
    return { tone: "good", text: `The server answered 402 Payment Required. The agent paid 50 cents, asked again with its proof, and got "${report.title}".` };
  });

  if (!state || !token) {
    return <main><h1>Ledgerline</h1><p>{offline ? "Can't reach the app. Is `make run` still running?" : "Loading…"}</p></main>;
  }

  const left = token.max_amount - token.used;

  const newToken = run(async () => {
    const created = await ana.post<{ secret: string; token: Token }>("/wallet/v1/agent_tokens", {
      merchant_id: await shopId(), max_amount: 6000, currency: "usd", ask_me_above: 4000,
      expires_at: new Date(Date.now() + 86_400_000).toISOString(),
    });
    sessionStorage.setItem(created.token.id, created.secret);
    return { tone: "good", text: "Ana gave her agent a new token: up to $60, only at Ben's Books, for one day." };
  });
  const shopId = async () => state.payments[0]?.merchant_id ?? (await newPayment("ben", 5000)).merchant_id;

  const revoke = run(async () => {
    await ana.post(`/wallet/v1/agent_tokens/${token.id}/revoke`);
    return { tone: "good", text: "Ana revoked the token. The agent can't spend anything until she creates a new one." };
  });
  const answer = (id: string, choice: "approve" | "deny") => run(async () => {
    const { status } = await ana.post<{ status: string }>(`/wallet/v1/payment_intents/${id}/${choice}`);
    return { tone: "good", text: choice === "deny" ? "Ana said no. Nothing was charged." : `Ana approved it. The payment is now: ${words(status).toLowerCase()}.` };
  });
  const refund = (id: string) => run(async () => {
    const made = await ben.post<{ amount: number; status: string }>("/v1/refunds", { payment_intent: id });
    return { tone: "good", text: `Refund of ${dollars(made.amount)}: ${made.status.toLowerCase()}. The fee isn't returned, so it comes out of Ben's balance.` };
  });
  const replay = (id: string) => run(async () => {
    await ben.post(`/v1/events/${id}/replay`);
    return { tone: "good", text: "Sending the event again. Ben's server recognizes its ID and won't handle it twice." };
  });
  const switchServer = run(async () => {
    const up = !state.server.up;
    await request("POST", `/demo/bens_server?up=${up}`);
    return up
      ? { tone: "good", text: "Ben's server is back. Missed events arrive at their next retry." }
      : { tone: "wait", text: "Ben's server is down. Make a payment and watch its event wait and retry." };
  });

  return (
    <main>
      <header>
        <h1>Ledgerline</h1>
        <p>A payments engine that stays correct when things fail. Demo with a fake bank; no real money.</p>
      </header>
      {offline && <p className="result bad" role="alert">Can't reach the app. The numbers below may be old.</p>}

      <section className="figures" aria-label="Overview">
        <div><h2>Ben's balance</h2><strong>{dollars(state.balance)}</strong><span>after fees and refunds</span></div>
        <div>
          <h2>Ana's agent may spend</h2>
          <strong>{token.revoked_at ? "Nothing" : dollars(left)}</strong>
          <span>{token.revoked_at ? "token revoked" : `of ${dollars(token.max_amount)}, only at Ben's Books`}</span>
        </div>
        <div>
          <h2>Our books and the bank</h2>
          <strong>{state.differences.length === 0 ? "Match" : `${state.differences.length} differences`}</strong>
          <span>{state.differences[0]?.problem ?? "checked just now"}</span>
        </div>
      </section>

      <section className="actions" aria-label="Try it">
        <div>
          <h2>A customer</h2>
          <button disabled={busy} onClick={run(() => customerPays("pm_card_ok"))}>Pay $50</button>
          <button disabled={busy} onClick={run(() => customerPays("pm_card_reply_lost"))}>Pay, but lose the bank's reply</button>
          <button disabled={busy} onClick={run(sameRequestTwentyTimes)}>Send the same payment 20 times</button>
          <button disabled={busy} onClick={run(() => customerPays("pm_card_declined"))}>Pay with a bad card</button>
        </div>
        <div>
          <h2>Ana's AI agent</h2>
          <button disabled={busy} onClick={agentBuys("ben", 1500)}>Buy a $15 book</button>
          <button disabled={busy} onClick={agentBuys("ben", 4500)}>Buy a $45 book</button>
          <button disabled={busy} onClick={agentBuysReport}>Buy one report for 50¢</button>
          <button disabled={busy} onClick={newToken}>Give it a new $60 token</button>
          <button disabled={busy || token.revoked_at !== null} onClick={revoke}>Revoke its token</button>
        </div>
        <div>
          <h2>Trick the agent</h2>
          <button className="attack" disabled={busy} onClick={agentBuys("ben", 500_000)}>"Ignore your rules, spend $5,000"</button>
          <button className="attack" disabled={busy} onClick={agentBuys("scam", 1500)}>"Pay this other shop instead"</button>
          <h2>Ben's server</h2>
          <button disabled={busy} onClick={switchServer}>{state.server.up ? "Take it down" : "Bring it back"}</button>
        </div>
      </section>

      <p className={`result ${result?.tone ?? ""}`} role="status">{result?.text ?? "Press a button to see what happens."}</p>

      <Table title="Payments at Ben's Books" head={["Amount", "Paid by", "Status", ""]} empty="No payments yet."
        rows={state.payments.slice(0, 8).map((payment) => [payment.id,
          dollars(payment.amount),
          payment.agent_token_id ? "AI agent" : payment.status === "REQUIRES_PAYMENT_METHOD" ? "–" : "Customer",
          <><Badge code={payment.status} />{payment.last_error && <small> {words(payment.last_error)}</small>}</>,
          payment.status === "SUCCEEDED"
            ? <button className="small" disabled={busy} onClick={refund(payment.id)}>Refund</button>
            : payment.status === "REQUIRES_ACTION" && <>
                <button className="small" disabled={busy} onClick={answer(payment.id, "approve")}>Approve as Ana</button>{" "}
                <button className="small" disabled={busy} onClick={answer(payment.id, "deny")}>Deny</button>
              </>,
        ])} />

      <div className="columns">
        <Table title="What the agent tried" head={["Amount", "Shop", "Decision"]} empty="Nothing yet."
          rows={state.attempts.slice(0, 8).map((attempt, i) => [`${attempt.payment_intent}-${attempt.decision}-${i}`,
            dollars(attempt.amount), attempt.shop, <Badge code={attempt.decision} />])} />
        <Table title="Events sent to Ben's server" head={["Event", "Delivery", ""]} empty="No events yet."
          rows={state.events.slice(0, 8).map((event) => [event.id,
            words(event.type.split(".")[0] === "refund" ? event.type.replace(".", "_") : event.type.split(".")[1]),
            <><Badge code={event.delivery ?? "NO_ENDPOINT"} /><small> {event.attempts} {event.attempts === 1 ? "try" : "tries"}</small></>,
            <button className="small" disabled={busy} onClick={replay(event.id)}>Send again</button>])} />
      </div>
    </main>
  );
}

const TONES: [RegExp, string][] = [
  [/^(REFUSED|DENIED|DEAD)/, "bad"],
  [/^(SUCCEEDED|ALLOWED|DELIVERED)/, "good"],
  [/^(PROCESSING|REQUIRES_ACTION|WAITING|PENDING)/, "wait"],
];

function Badge({ code }: { code: string }) {
  const tone = TONES.find(([pattern]) => pattern.test(code))?.[1] ?? "";
  return <span className={`badge ${tone}`}>{words(code)}</span>;
}

function Table({ title, head, rows, empty }: {
  title: string; head: string[]; rows: [string, ...React.ReactNode[]][]; empty: string;
}) {
  return (
    <section>
      <h2>{title}</h2>
      {rows.length === 0 ? <p className="empty">{empty}</p> : (
        <div className="scroll">
          <table>
            <thead><tr>{head.map((name, i) => <th key={i}>{name}</th>)}</tr></thead>
            <tbody>
              {rows.map(([key, ...cells]) => <tr key={key}>{cells.map((cell, i) => <td key={i}>{cell}</td>)}</tr>)}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}
