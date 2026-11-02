// Facilitators: mock (verifies EIP-3009 signature locally, settlement is simulated) and remote (HTTP)
import { randomBytes } from "node:crypto";
import { verifyTypedData } from "viem";
import {
  type Authorization,
  type PaymentPayload,
  type Requirements,
  type SettleResponse,
  type VerifyResponse,
  NETWORKS,
  TRANSFER_WITH_AUTHORIZATION_TYPES,
  amountOf,
  chainIdOf,
  networkId,
} from "./x402.js";

export interface Facilitator {
  supported(): Promise<unknown>;
  verify(version: number, payload: PaymentPayload, req: Requirements): Promise<VerifyResponse>;
  settle(version: number, payload: PaymentPayload, req: Requirements): Promise<SettleResponse>;
}

/**
 * Mock facilitator: does not need chain or funds.
 * Verification follows exact EVM scheme: signature, recipient, value, validity window, replay protection.
 * Settlement is simulated: returns random transaction hash.
 */
export class MockFacilitator implements Facilitator {
  private used = new Map<string, string>();
  settled = 0;

  async supported() {
    const kinds = NETWORKS.flatMap((n) => [
      { x402Version: 1, scheme: "exact", network: networkId(n, 1) },
      { x402Version: 2, scheme: "exact", network: networkId(n, 2) },
    ]);
    return { kinds, extensions: [], signers: { "eip155:*": [] } };
  }

  async verify(version: number, p: PaymentPayload, req: Requirements, now = Math.floor(Date.now() / 1000)): Promise<VerifyResponse> {
    const bad = (invalidReason: string, payer?: string): VerifyResponse => ({ isValid: false, invalidReason, payer });
    try {
      const auth: Authorization | undefined = p?.payload?.authorization;
      const signature = p?.payload?.signature;
      if (!auth || !signature) return bad("invalid_payload");
      const payer = auth.from;

      if (req.scheme !== "exact") return bad("unsupported_scheme", payer);

      // payload must be for the same scheme/network
      const pScheme = version >= 2 ? p.accepted?.scheme : p.scheme;
      const pNetwork = version >= 2 ? p.accepted?.network : p.network;
      if (pScheme !== req.scheme) return bad("invalid_scheme", payer);
      if (pNetwork !== req.network) return bad("invalid_network", payer);

      const chainId = chainIdOf(req.network);
      if (chainId === undefined) return bad("invalid_network", payer);
      const name = req.extra?.name;
      const ver = req.extra?.version;
      if (!name || !ver) return bad("missing_eip712_domain", payer);

      if (auth.to.toLowerCase() !== req.payTo.toLowerCase()) return bad("invalid_exact_evm_payload_recipient_mismatch", payer);
      if (BigInt(auth.value) !== amountOf(req)) return bad("invalid_exact_evm_payload_authorization_value", payer);
      if (now < Number(auth.validAfter)) return bad("invalid_exact_evm_payload_authorization_valid_after", payer);
      if (now >= Number(auth.validBefore)) return bad("invalid_exact_evm_payload_authorization_valid_before", payer);

      const ok = await verifyTypedData({
        address: auth.from as `0x${string}`,
        domain: { name, version: ver, chainId, verifyingContract: req.asset as `0x${string}` },
        types: TRANSFER_WITH_AUTHORIZATION_TYPES,
        primaryType: "TransferWithAuthorization",
        message: {
          from: auth.from as `0x${string}`,
          to: auth.to as `0x${string}`,
          value: BigInt(auth.value),
          validAfter: BigInt(auth.validAfter),
          validBefore: BigInt(auth.validBefore),
          nonce: auth.nonce as `0x${string}`,
        },
        signature: signature as `0x${string}`,
      });
      if (!ok) return bad("invalid_exact_evm_payload_signature", payer);

      if (this.used.has(this.key(auth))) return bad("nonce_already_used", payer);

      return { isValid: true, payer };
    } catch (e) {
      return bad(`invalid_payload: ${(e as Error).message}`);
    }
  }

  async settle(version: number, p: PaymentPayload, req: Requirements): Promise<SettleResponse> {
    const v = await this.verify(version, p, req);
    if (!v.isValid) {
      return { success: false, errorReason: v.invalidReason, payer: v.payer, transaction: "", network: req.network };
    }
    const auth = p.payload.authorization;
    this.used.set(this.key(auth), auth.from);
    this.settled++;
    return {
      success: true,
      payer: auth.from,
      transaction: "0x" + randomBytes(32).toString("hex"),
      network: req.network,
    };
  }

  private key(a: Authorization) {
    return `${a.from.toLowerCase()}:${a.nonce.toLowerCase()}`;
  }
}

/** Remote facilitator over HTTP: GET /supported, POST /verify, POST /settle */
export class RemoteFacilitator implements Facilitator {
  constructor(private url: string) {}

  private async post(path: string, version: number, payload: PaymentPayload, req: Requirements) {
    const r = await fetch(`${this.url.replace(/\/$/, "")}${path}`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ x402Version: version, paymentPayload: payload, paymentRequirements: req }),
    });
    return r.json();
  }

  async supported() {
    const r = await fetch(`${this.url.replace(/\/$/, "")}/supported`);
    return r.json();
  }

  async verify(version: number, p: PaymentPayload, req: Requirements): Promise<VerifyResponse> {
    return (await this.post("/verify", version, p, req)) as VerifyResponse;
  }

  async settle(version: number, p: PaymentPayload, req: Requirements): Promise<SettleResponse> {
    return (await this.post("/settle", version, p, req)) as SettleResponse;
  }
}
