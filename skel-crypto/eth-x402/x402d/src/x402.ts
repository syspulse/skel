// x402 protocol types and helpers (v1 and v2), scheme `exact` on EVM (EIP-3009)
//
// v1: 402 body JSON, headers: X-PAYMENT, X-PAYMENT-RESPONSE, network "base-sepolia"
// v2: 402 header PAYMENT-REQUIRED, headers: PAYMENT-SIGNATURE, PAYMENT-RESPONSE, network "eip155:84532"

export const HEADER_V1_PAYMENT = "x-payment";
export const HEADER_V1_RESPONSE = "X-PAYMENT-RESPONSE";
export const HEADER_V2_REQUIRED = "PAYMENT-REQUIRED";
export const HEADER_V2_SIGNATURE = "payment-signature";
export const HEADER_V2_RESPONSE = "PAYMENT-RESPONSE";

export type Hex = `0x${string}`;

export interface Net {
  name: string;
  chainId: number;
  usdc: Hex;
  usdcName: string;
  usdcVersion: string;
}

export const NETWORKS: Net[] = [
  { name: "base-sepolia", chainId: 84532, usdc: "0x036CbD53842c5426634e7929541eC2318f3dCF7e", usdcName: "USDC", usdcVersion: "2" },
  { name: "base", chainId: 8453, usdc: "0x833589fCD6eDb6E08f4c7C32D4f71b54bdA02913", usdcName: "USD Coin", usdcVersion: "2" },
];

export function chainIdOf(network: string): number | undefined {
  const n = network.trim();
  if (n.startsWith("eip155:")) {
    const id = Number(n.slice("eip155:".length));
    return Number.isFinite(id) ? id : undefined;
  }
  return NETWORKS.find((x) => x.name === n)?.chainId;
}

export function netByChain(chainId: number): Net | undefined {
  return NETWORKS.find((x) => x.chainId === chainId);
}

export function networkId(net: Net, version: number): string {
  return version >= 2 ? `eip155:${net.chainId}` : net.name;
}

// Requirements are kept in v2 shape internally: `amount`. v1 uses `maxAmountRequired`
export interface Requirements {
  scheme: string;
  network: string;
  amount?: string;
  maxAmountRequired?: string;
  asset: string;
  payTo: string;
  maxTimeoutSeconds: number;
  extra?: { name?: string; version?: string; [k: string]: unknown };
  resource?: string;
  description?: string;
  mimeType?: string;
}

export interface Authorization {
  from: string;
  to: string;
  value: string;
  validAfter: string;
  validBefore: string;
  nonce: string;
}

export interface PaymentPayload {
  x402Version: number;
  // v1
  scheme?: string;
  network?: string;
  // v2
  resource?: { url: string; description?: string; mimeType?: string };
  accepted?: Requirements;
  payload: { signature: string; authorization: Authorization };
  extensions?: unknown;
}

export interface VerifyResponse {
  isValid: boolean;
  invalidReason?: string;
  payer?: string;
}

export interface SettleResponse {
  success: boolean;
  errorReason?: string;
  payer?: string;
  transaction: string;
  network: string;
}

export function amountOf(r: Requirements): bigint {
  return BigInt(r.amount ?? r.maxAmountRequired ?? "0");
}

export function encode64(o: unknown): string {
  return Buffer.from(JSON.stringify(o), "utf8").toString("base64");
}

export function decode64<T = unknown>(s: string): T {
  const b = Buffer.from(s.trim(), "base64");
  return JSON.parse(b.toString("utf8")) as T;
}

export const TRANSFER_WITH_AUTHORIZATION_TYPES = {
  TransferWithAuthorization: [
    { name: "from", type: "address" },
    { name: "to", type: "address" },
    { name: "value", type: "uint256" },
    { name: "validAfter", type: "uint256" },
    { name: "validBefore", type: "uint256" },
    { name: "nonce", type: "bytes32" },
  ],
} as const;
