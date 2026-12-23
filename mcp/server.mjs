// Lets an AI assistant pay with a limited token. There is deliberately no tool
// for creating tokens, raising limits or approving payments: even an assistant
// that has been tricked has no way to ask for those.
import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { StdioServerTransport } from "@modelcontextprotocol/sdk/server/stdio.js";
import { z } from "zod";

const url = process.env.LEDGERLINE_URL ?? "http://localhost:8080";
const token = process.env.LEDGERLINE_AGENT_TOKEN;
if (!token) {
  console.error("Set LEDGERLINE_AGENT_TOKEN to an agent token.");
  process.exit(1);
}

async function call(method, path) {
  try {
    const response = await fetch(`${url}/agent/v1${path}`, {
      method,
      headers: { Authorization: `Bearer ${token}` },
      signal: AbortSignal.timeout(15_000),
    });
    return { content: [{ type: "text", text: await response.text() }], isError: !response.ok };
  } catch (error) {
    const text = method === "POST"
      ? "No answer. The payment may have gone through, so check it with get_payment before trying again."
      : `Could not reach Ledgerline: ${error.message}`;
    return { content: [{ type: "text", text }], isError: true };
  }
}

const paymentId = { payment_id: z.string().regex(/^pi_[0-9a-f]+$/).describe("Starts with pi_") };
const server = new McpServer({ name: "ledgerline", version: "0.1.0" });

server.registerTool("check_remaining_budget", {
  description: "How much you may still spend, at which shop, and until when. Amounts are in cents.",
  annotations: { readOnlyHint: true },
}, () => call("GET", "/budget"));

server.registerTool("get_payment", {
  description: "Look up a payment: the shop, the amount in cents and its status.",
  inputSchema: paymentId,
  annotations: { readOnlyHint: true },
}, ({ payment_id }) => call("GET", `/payment_intents/${payment_id}`));

server.registerTool("pay", {
  description:
    "Pay a payment with the owner's card. REQUIRES_ACTION means the owner has to approve it first: tell them, and " +
    "do not try again. PROCESSING means the bank has not answered yet: check later with get_payment. If it is " +
    "refused, tell the owner why.",
  inputSchema: paymentId,
  annotations: { destructiveHint: true, idempotentHint: true },
}, ({ payment_id }) => call("POST", `/payment_intents/${payment_id}/pay`));

await server.connect(new StdioServerTransport());
