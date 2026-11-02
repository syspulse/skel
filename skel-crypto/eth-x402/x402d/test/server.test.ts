import { after, before, describe, it } from "node:test";
import assert from "node:assert/strict";
import type { AddressInfo } from "node:net";
import type { Server } from "node:http";
import { randomBytes } from "node:crypto";
import { generatePrivateKey, privateKeyToAccount } from "viem/accounts";
import { configFromEnv, createApp } from "../src/server.js";
import { decode64, encode64, TRANSFER_WITH_AUTHORIZATION_TYPES, NETWORKS, chainIdOf } from "../src/x402.js";

// Hardhat account #0
const SK = "0xac0974bec39a17e36ba4a6b4d238ff944bacb478cbed5efcae784d7bf4f2ff80";
const ADDR = "0xf39Fd6e51aad88F6F4ce6aB8827279cffFb92266";

async function start(env: Record<string, string>) {
  const config = configFromEnv({ ...env, PORT: "0", HOST: "127.0.0.1" } as NodeJS.ProcessEnv);
  const app = createApp(config);
  const server: Server = await new Promise((r) => {
    const s = app.listen(0, "127.0.0.1", () => r(s));
  });
  const url = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  return { server, url };
}

// buyer: signs EIP-3009 authorization
async function pay(url: string, req: any, version: number, sk: `0x${string}` = SK) {
  const account = privateKeyToAccount(sk);
  const now = Math.floor(Date.now() / 1000);
  const authorization = {
    from: account.address,
    to: req.payTo,
    value: req.amount ?? req.maxAmountRequired,
    validAfter: String(now - 600),
    validBefore: String(now + req.maxTimeoutSeconds),
    nonce: ("0x" + randomBytes(32).toString("hex")) as `0x${string}`,
  };
  const signature = await account.signTypedData({
    domain: { name: req.extra.name, version: req.extra.version, chainId: chainIdOf(req.network)!, verifyingContract: req.asset },
    types: TRANSFER_WITH_AUTHORIZATION_TYPES,
    primaryType: "TransferWithAuthorization",
    message: {
      from: authorization.from,
      to: authorization.to,
      value: BigInt(authorization.value),
      validAfter: BigInt(authorization.validAfter),
      validBefore: BigInt(authorization.validBefore),
      nonce: authorization.nonce,
    },
  });
  const inner = { signature, authorization };
  return version >= 2
    ? { x402Version: 2, resource: { url }, accepted: req, payload: inner }
    : { x402Version: 1, scheme: req.scheme, network: req.network, payload: inner };
}

describe("x402d both versions", () => {
  let s: { server: Server; url: string };
  before(async () => {
    s = await start({ X402_VERSION: "both", NETWORKS: "base-sepolia,base" });
  });
  after(() => s.server.close());

  it("health and free resource", async () => {
    assert.equal((await fetch(`${s.url}/health`)).status, 200);
    assert.equal((await fetch(`${s.url}/api/v1/x402/free`)).status, 200);
  });

  it("402 has v2 header and v1 body", async () => {
    const r = await fetch(`${s.url}/api/v1/x402/service1`);
    assert.equal(r.status, 402);
    const v2 = decode64<any>(r.headers.get("payment-required")!);
    assert.equal(v2.x402Version, 2);
    assert.equal(v2.accepts.length, 2);
    assert.equal(v2.accepts[0].network, "eip155:84532");
    assert.equal(v2.accepts[0].amount, "1000");
    assert.equal(v2.resource.url, `${s.url}/api/v1/x402/service1`);
    const v1: any = await r.json();
    assert.equal(v1.x402Version, 1);
    assert.equal(v1.accepts[0].network, "base-sepolia");
    assert.equal(v1.accepts[0].maxAmountRequired, "1000");
  });

  it("service1 and service2 have different price and payTo", async () => {
    const r1 = decode64<any>((await fetch(`${s.url}/api/v1/x402/service1`)).headers.get("payment-required")!);
    const r2 = decode64<any>((await fetch(`${s.url}/api/v1/x402/service2`)).headers.get("payment-required")!);
    assert.equal(r1.accepts[0].amount, "1000");
    assert.equal(r2.accepts[0].amount, "10000");
    assert.notEqual(r1.accepts[0].payTo, r2.accepts[0].payTo);
  });

  for (const svc of ["service1", "service2"]) {
    it(`v2 flow ${svc}`, async () => {
      const url = `${s.url}/api/v1/x402/${svc}`;
      const r0 = await fetch(url);
      const pr = decode64<any>(r0.headers.get("payment-required")!);
      const p = await pay(url, pr.accepts[0], 2);
      const r1 = await fetch(url, { headers: { "PAYMENT-SIGNATURE": encode64(p) } });
      assert.equal(r1.status, 200);
      const settle = decode64<any>(r1.headers.get("payment-response")!);
      assert.equal(settle.success, true);
      assert.match(settle.transaction, /^0x[0-9a-f]{64}$/);
      assert.equal(settle.payer.toLowerCase(), ADDR.toLowerCase());
      assert.equal(((await r1.json()) as any).service, svc);
    });

    it(`v1 flow ${svc}`, async () => {
      const url = `${s.url}/api/v1/x402/${svc}`;
      const pr: any = await (await fetch(url)).json();
      const p = await pay(url, pr.accepts[0], 1);
      const r1 = await fetch(url, { headers: { "X-PAYMENT": encode64(p) } });
      assert.equal(r1.status, 200);
      assert.equal(decode64<any>(r1.headers.get("x-payment-response")!).success, true);
    });
  }

  it("pays on the second network (base)", async () => {
    const url = `${s.url}/api/v1/x402/service1`;
    const pr = decode64<any>((await fetch(url)).headers.get("payment-required")!);
    const req = pr.accepts.find((a: any) => a.network === "eip155:8453");
    const r1 = await fetch(url, { headers: { "PAYMENT-SIGNATURE": encode64(await pay(url, req, 2)) } });
    assert.equal(r1.status, 200);
  });

  it("rejects replay", async () => {
    const url = `${s.url}/api/v1/x402/service1`;
    const pr = decode64<any>((await fetch(url)).headers.get("payment-required")!);
    const h = { "PAYMENT-SIGNATURE": encode64(await pay(url, pr.accepts[0], 2)) };
    assert.equal((await fetch(url, { headers: h })).status, 200);
    const r2 = await fetch(url, { headers: h });
    assert.equal(r2.status, 402);
    assert.equal(decode64<any>(r2.headers.get("payment-required")!).error, "nonce_already_used");
  });

  it("rejects wrong amount", async () => {
    const url = `${s.url}/api/v1/x402/service2`;
    const pr = decode64<any>((await fetch(url)).headers.get("payment-required")!);
    const cheap = { ...pr.accepts[0], amount: "1000" };
    const r = await fetch(url, { headers: { "PAYMENT-SIGNATURE": encode64(await pay(url, cheap, 2)) } });
    assert.equal(r.status, 402);
  });

  it("rejects wrong signer", async () => {
    const url = `${s.url}/api/v1/x402/service1`;
    const pr = decode64<any>((await fetch(url)).headers.get("payment-required")!);
    const p: any = await pay(url, pr.accepts[0], 2, generatePrivateKey());
    // claim to be somebody else
    p.payload.authorization.from = ADDR;
    const r = await fetch(url, { headers: { "PAYMENT-SIGNATURE": encode64(p) } });
    assert.equal(r.status, 402);
    assert.equal(decode64<any>(r.headers.get("payment-required")!).error, "invalid_exact_evm_payload_signature");
  });

  it("rejects expired authorization", async () => {
    const url = `${s.url}/api/v1/x402/service1`;
    const pr = decode64<any>((await fetch(url)).headers.get("payment-required")!);
    const req = { ...pr.accepts[0], maxTimeoutSeconds: -10 };
    const r = await fetch(url, { headers: { "PAYMENT-SIGNATURE": encode64(await pay(url, req, 2)) } });
    assert.equal(r.status, 402);
  });

  it("rejects garbage header", async () => {
    const r = await fetch(`${s.url}/api/v1/x402/service1`, { headers: { "PAYMENT-SIGNATURE": "!!!" } });
    assert.equal(r.status, 402);
  });

  it("discovery lists services", async () => {
    const d: any = await (await fetch(`${s.url}/api/v1/x402/discovery/resources?type=http&limit=10&offset=0`)).json();
    assert.equal(d.items.length, 2);
    assert.equal(d.pagination.total, 2);
    assert.equal(d.items[0].resource, `${s.url}/api/v1/x402/service1`);
    assert.equal(d.items[1].accepts[0].payTo, "0x857b06519E91e3A54538791bDbb0E22373e36b66");
  });

  it("facilitator supported / verify / settle", async () => {
    const sup: any = await (await fetch(`${s.url}/facilitator/supported`)).json();
    assert.ok(sup.kinds.some((k: any) => k.x402Version === 2 && k.network === "eip155:84532"));
    assert.ok(sup.kinds.some((k: any) => k.x402Version === 1 && k.network === "base"));

    const url = `${s.url}/api/v1/x402/service1`;
    const pr = decode64<any>((await fetch(url)).headers.get("payment-required")!);
    const req = pr.accepts[0];
    const payload = await pay(url, req, 2);
    const body = JSON.stringify({ x402Version: 2, paymentPayload: payload, paymentRequirements: req });
    const post = (path: string, b: string) =>
      fetch(`${s.url}/facilitator/${path}`, { method: "POST", headers: { "content-type": "application/json" }, body: b }).then((r) => r.json() as Promise<any>);

    const v = await post("verify", body);
    assert.equal(v.isValid, true);
    assert.equal(v.payer.toLowerCase(), ADDR.toLowerCase());

    const bad = await post("verify", JSON.stringify({ x402Version: 2, paymentPayload: payload, paymentRequirements: { ...req, amount: "5" } }));
    assert.equal(bad.isValid, false);
    assert.equal(bad.invalidReason, "invalid_exact_evm_payload_authorization_value");

    const st = await post("settle", body);
    assert.equal(st.success, true);
    // replay
    const st2 = await post("settle", body);
    assert.equal(st2.success, false);
  });
});

describe("x402d v2 only", () => {
  let s: { server: Server; url: string };
  before(async () => {
    s = await start({ X402_VERSION: "2" });
  });
  after(() => s.server.close());

  it("402 has only header", async () => {
    const r = await fetch(`${s.url}/api/v1/x402/service1`);
    assert.equal(r.status, 402);
    assert.ok(r.headers.get("payment-required"));
    assert.deepEqual(await r.json(), {});
  });

  it("rejects v1 payment", async () => {
    const url = `${s.url}/api/v1/x402/service1`;
    const pr = decode64<any>((await fetch(url)).headers.get("payment-required")!);
    const req = { ...pr.accepts[0], network: "base-sepolia" };
    const p = await pay(url, req, 1);
    const r = await fetch(url, { headers: { "X-PAYMENT": encode64(p) } });
    assert.equal(r.status, 402);
  });
});

describe("x402d v1 only", () => {
  let s: { server: Server; url: string };
  before(async () => {
    s = await start({ X402_VERSION: "1" });
  });
  after(() => s.server.close());

  it("402 has only body", async () => {
    const r = await fetch(`${s.url}/api/v1/x402/service1`);
    assert.equal(r.status, 402);
    assert.equal(r.headers.get("payment-required"), null);
    const b: any = await r.json();
    assert.equal(b.x402Version, 1);
    assert.equal(b.error, "X-PAYMENT header is required");
  });
});

describe("networks", () => {
  it("resolves chain ids", () => {
    assert.equal(chainIdOf("eip155:84532"), 84532);
    assert.equal(chainIdOf("base-sepolia"), 84532);
    assert.equal(chainIdOf("base"), 8453);
    assert.equal(chainIdOf("nope"), undefined);
    assert.equal(NETWORKS.length, 2);
  });
});
