// Uses the MCP server the way an assistant would. Needs a freshly started `make run`.
import assert from "node:assert/strict";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StdioClientTransport } from "@modelcontextprotocol/sdk/client/stdio.js";

const url = process.env.LEDGERLINE_URL ?? "http://localhost:8080";

async function createPayment(shopKey, amount) {
  const response = await fetch(`${url}/v1/payment_intents`, {
    method: "POST",
    headers: { Authorization: `Bearer ${shopKey}`, "Content-Type": "application/json" },
    body: JSON.stringify({ amount, currency: "usd" }),
  });
  return (await response.json()).id;
}

const client = new Client({ name: "test", version: "1" });
await client.connect(new StdioClientTransport({
  command: process.execPath,
  args: [new URL("server.mjs", import.meta.url).pathname],
  env: { ...process.env, LEDGERLINE_URL: url, LEDGERLINE_AGENT_TOKEN: "agt_test_ana" },
}));
const use = async (name, args = {}) => {
  const result = await client.callTool({ name, arguments: args });
  return { refused: result.isError === true, text: result.content[0].text };
};

const { tools } = await client.listTools();
assert.deepEqual(tools.map((tool) => tool.name).sort(), ["check_remaining_budget", "get_payment", "pay"]);

const before = JSON.parse((await use("check_remaining_budget")).text).left;
const book = await createPayment("sk_test_ben", 1000);
assert.equal(JSON.parse((await use("pay", { payment_id: book })).text).status, "SUCCEEDED");
assert.equal(JSON.parse((await use("get_payment", { payment_id: book })).text).status, "SUCCEEDED");
assert.equal(JSON.parse((await use("check_remaining_budget")).text).left, before - 1000);

const scam = await use("pay", { payment_id: await createPayment("sk_test_scam", 1000) });
assert.ok(scam.refused && scam.text.includes("agent_wrong_shop"), scam.text);
const huge = await use("pay", { payment_id: await createPayment("sk_test_ben", 500_000) });
assert.ok(huge.refused && huge.text.includes("agent_over_limit"), huge.text);
const large = await use("pay", { payment_id: await createPayment("sk_test_ben", 4500) });
assert.equal(JSON.parse(large.text).status, "REQUIRES_ACTION");
assert.ok((await use("get_payment", { payment_id: "../budget" })).refused);

await client.close();
console.log("MCP: all checks passed");
