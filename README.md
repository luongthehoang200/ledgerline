# Ledgerline

[![CI/CD](https://github.com/luongthehoang200/ledgerline/actions/workflows/ci-cd.yml/badge.svg)](https://github.com/luongthehoang200/ledgerline/actions/workflows/ci-cd.yml)

A small Stripe-inspired payments engine in Java, built to stay correct when things
fail. AI agents can pay with it too, within limits their owner sets.

It uses a fake bank and fake test cards. No real money moves.

![Demo: a lost bank reply is resolved, 20 duplicate requests charge once, and a tricked AI agent is blocked](docs/demo.gif)

## What it does

- **Never charges twice.** Requests can be repeated safely, and a lost bank reply is
  resolved instead of guessed.
- **Accounts for every cent** in a double-entry ledger that the database itself
  keeps balanced and unchangeable.
- **Delivers signed webhooks** with retries, even if the app crashes or the shop's
  server is down for a while.
- **Limits AI agents** to one shop, a spending limit and an end date, with owner approval for
  large amounts. The limits hold even if the agent is tricked, because the engine
  enforces them and not the prompt.
- **Sells single requests** using HTTP 402: an agent pays 50 cents and gets one report.

## Does it work when things fail?

`make failure-test` sends about 3,400 payments, many of them twice, while killing the
app 3 times and losing bank messages. It then compares the result with the bank's
own records. One run on an Apple Silicon laptop, with everything on the same machine:

| | |
|---|---|
| Payments that succeeded | 3,195 in 11.8 seconds |
| Duplicate requests sent | 3,431 |
| Bank requests with no first answer | 1,052 |
| **Charged twice** | **0** |
| **Ledger differences from the bank** | **0** |
| **Agents over their limit** (all 40 tried) | **0** |

To check that the test can fail, I broke the code on purpose:

| Change | What the test reported |
|---|---|
| Ignore idempotency keys | 1,012 extra payments |
| Remove the agent spending limit | All 40 agents overspent |
| Treat a bank timeout as a failure | 473 payments charged more than once |

## Run it

With Docker:

```bash
docker compose up --build   # then open http://localhost:8080
```

Without Docker, it needs Java 21 and Node 22 or newer, on an Apple Silicon Mac or x86-64 Linux. PostgreSQL is
downloaded and started for you.

```bash
make run            # then open http://localhost:8080
make test           # against a real PostgreSQL
make failure-test   # about 40 seconds
```

## How it works

**A bank timeout is not a failure.** The customer may have been charged. So every bank
operation is saved with its own reference before the bank is called. If no answer
comes, the payment stays `PROCESSING` and a background job asks again with the same
reference, which the bank recognizes.

**One transaction per outcome.** The payment's status, its ledger entries and its
webhook event are saved together, so a crash cannot leave one without the others.

**The database decides races.** Claiming an idempotency key and spending an agent's budget
are each a single SQL statement. There is no gap between checking and acting for
another request to slip into.

**Problems are visible.** While the app runs, `curl localhost:8081/actuator/prometheus` shows
how long payments and bank calls take, the age of the oldest unanswered payment, and
how many webhooks are waiting or were given up on.

[The spec](docs/SPEC.md) explains each part, why it exists and what was left out.

## CI/CD

Every pull request runs the tests, the failure test, and a check that starts the Docker image
and pays through it with an AI agent's tools. After merging to `main`, if all of them pass, the image is
published to `ghcr.io/luongthehoang200/ledgerline`. It is not deployed anywhere.

## Known limits

- The bank is a simulation. A real one would need its own integration and certification.
- A webhook address is checked just before sending, but its DNS could still change in
  between. A real deployment should also block private addresses at the network level.
- Only US dollars are supported.
