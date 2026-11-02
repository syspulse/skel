// x402d: x402 test server
//
// Resource server with paid APIs:
//   GET /api/v1/x402/service1   0.001 USDC
//   GET /api/v1/x402/service2   0.01 USDC
// and built-in (mock) facilitator:
//   GET  /facilitator/supported
//   POST /facilitator/verify
//   POST /facilitator/settle
// and resources discovery (Bazaar format): 
//   GET  /api/v1/x402/discovery/resources
//
// Environment:
//   PORT=4021 HOST=0.0.0.0
//   X402_VERSION=both|1|2          protocol version offered in 402 (both: v2 in PAYMENT-REQUIRED header, v1 in body)
//   NETWORKS=base-sepolia[,base]   networks offered
//   PAY_TO=0x...                   payTo address of service1
//   PAY_TO_2=0x...                 payTo address of service2
//   FACILITATOR_URL=               remote facilitator (default: built-in mock)
import express, { type Request, type Response } from "express";
import { pathToFileURL } from "node:url";
import {
  type Net,
  type PaymentPayload,
  type Requirements,
  HEADER_V1_PAYMENT,
  HEADER_V1_RESPONSE,
  HEADER_V2_REQUIRED,
  HEADER_V2_RESPONSE,
  HEADER_V2_SIGNATURE,
  NETWORKS,
  decode64,
  encode64,
  networkId,
} from "./x402.js";
import { type Facilitator, MockFacilitator, RemoteFacilitator } from "./facilitator.js";

export interface ServerConfig {
  port: number;
  host: string;
  version: "both" | "1" | "2";
  networks: string[];
  payTo: string;
  payTo2: string;
  facilitatorUrl?: string;
}

export function configFromEnv(env = process.env): ServerConfig {
  return {
    port: Number(env.PORT ?? 4021),
    host: env.HOST ?? "0.0.0.0",
    version: (env.X402_VERSION ?? "both") as ServerConfig["version"],
    networks: (env.NETWORKS ?? "base-sepolia").split(",").map((s) => s.trim()).filter(Boolean),
    // addresses from x402 documentation
    payTo: env.PAY_TO ?? "0x209693Bc6afc0C5328bA36FaF03C514EF312287C",
    payTo2: env.PAY_TO_2 ?? "0x857b06519E91e3A54538791bDbb0E22373e36b66",
    facilitatorUrl: env.FACILITATOR_URL || undefined,
  };
}

interface Service {
  name: string;
  // atomic units (USDC has 6 decimals)
  price: bigint;
  description: string;
  payTo: (c: ServerConfig) => string;
}

const SERVICES: Service[] = [
  { name: "service1", price: 1000n, description: "x402d test service 1 (0.001 USDC)", payTo: (c) => c.payTo },
  { name: "service2", price: 10000n, description: "x402d test service 2 (0.01 USDC)", payTo: (c) => c.payTo2 },
];

function nets(c: ServerConfig): Net[] {
  const nn = c.networks.map((n) => NETWORKS.find((x) => x.name === n));
  const unknown = c.networks.filter((_, i) => !nn[i]);
  if (unknown.length) throw new Error(`unknown networks: ${unknown.join(",")}`);
  return nn as Net[];
}

export function createApp(config: ServerConfig, facilitator?: Facilitator) {
  const fac: Facilitator = facilitator ?? (config.facilitatorUrl ? new RemoteFacilitator(config.facilitatorUrl) : new MockFacilitator());
  const offered = nets(config);

  const baseUrl = (req: Request) => `${req.protocol}://${req.get("host")}`;

  function requirements(s: Service, version: number, resource: string): Requirements[] {
    return offered.map((n) => {
      const r: Requirements = {
        scheme: "exact",
        network: networkId(n, version),
        asset: n.usdc,
        payTo: s.payTo(config),
        maxTimeoutSeconds: 60,
        extra: { name: n.usdcName, version: n.usdcVersion },
      };
      if (version >= 2) {
        r.amount = s.price.toString();
      } else {
        r.maxAmountRequired = s.price.toString();
        r.resource = resource;
        r.description = s.description;
        r.mimeType = "application/json";
      }
      return r;
    });
  }

  function send402(res: Response, s: Service, resource: string, error: string) {
    const v1 = { x402Version: 1, error, accepts: requirements(s, 1, resource) };
    const v2 = {
      x402Version: 2,
      error,
      resource: { url: resource, description: s.description, mimeType: "application/json" },
      accepts: requirements(s, 2, resource),
      extensions: {},
    };
    const mode = config.version;
    if (mode === "1") {
      res.status(402).json(v1);
    } else if (mode === "2") {
      res.status(402).set(HEADER_V2_REQUIRED, encode64(v2)).json({});
    } else {
      res.status(402).set(HEADER_V2_REQUIRED, encode64(v2)).json(v1);
    }
  }

  function paywall(s: Service) {
    return async (req: Request, res: Response) => {
      const resource = `${baseUrl(req)}/api/v1/x402/${s.name}`;

      const h2 = req.header(HEADER_V2_SIGNATURE);
      const h1 = req.header(HEADER_V1_PAYMENT);
      const header = h2 ?? h1;

      if (!header) {
        const err = config.version === "1" ? "X-PAYMENT header is required" : "PAYMENT-SIGNATURE header is required";
        return send402(res, s, resource, err);
      }

      let payload: PaymentPayload;
      try {
        payload = decode64<PaymentPayload>(header);
      } catch {
        return send402(res, s, resource, "invalid_payment_header");
      }

      const version = payload.x402Version ?? (h2 ? 2 : 1);
      if (config.version !== "both" && String(version) !== config.version) {
        return send402(res, s, resource, `unsupported x402Version: ${version}`);
      }

      // find requirement which client paid for
      const reqs = requirements(s, version, resource);
      const network = version >= 2 ? payload.accepted?.network : payload.network;
      const accepted = reqs.find(
        (r) =>
          r.network === network &&
          (version < 2 || (payload.accepted?.payTo?.toLowerCase() === r.payTo.toLowerCase() && payload.accepted?.amount === r.amount)),
      );
      if (!accepted) return send402(res, s, resource, "unsupported_payment_requirements");

      const v = await fac.verify(version, payload, accepted);
      if (!v.isValid) return send402(res, s, resource, v.invalidReason ?? "invalid_payment");

      // resource handler runs after verification and before settlement
      const body = { service: s.name, payer: v.payer, data: `paid content of ${s.name}`, ts: new Date().toISOString() };

      const settlement = await fac.settle(version, payload, accepted);
      if (!settlement.success) return send402(res, s, resource, settlement.errorReason ?? "settlement_failed");

      const enc = encode64(settlement);
      res.set(HEADER_V2_RESPONSE, enc).set(HEADER_V1_RESPONSE, enc).status(200).json(body);
    };
  }

  const app = express();
  app.use(express.json());

  // browsers and tools must be able to read x402 headers
  app.use((_req, res, next) => {
    res.set("Access-Control-Allow-Origin", "*");
    res.set("Access-Control-Allow-Headers", `${HEADER_V1_PAYMENT},${HEADER_V2_SIGNATURE},content-type`);
    res.set("Access-Control-Expose-Headers", `${HEADER_V2_REQUIRED},${HEADER_V2_RESPONSE},${HEADER_V1_RESPONSE}`);
    next();
  });

  app.get("/health", (_req, res) => {
    res.json({ status: "ok", version: config.version, networks: config.networks });
  });

  app.get("/api/v1/x402/free", (_req, res) => {
    res.json({ service: "free" });
  });

  for (const s of SERVICES) {
    app.get(`/api/v1/x402/${s.name}`, paywall(s));
  }

  // discovery (Bazaar format)
  app.get("/api/v1/x402/discovery/resources", (req, res) => {
    const limit = Number(req.query.limit ?? 100);
    const offset = Number(req.query.offset ?? 0);
    const items = SERVICES.map((s) => {
      const resource = `${baseUrl(req)}/api/v1/x402/${s.name}`;
      return {
        resource,
        type: "http",
        x402Version: 2,
        accepts: requirements(s, 2, resource),
        description: s.description,
        serviceName: s.name,
        lastUpdated: new Date().toISOString(),
      };
    });
    res.json({
      x402Version: 2,
      items: items.slice(offset, offset + limit),
      pagination: { limit, offset, total: items.length },
    });
  });

  // facilitator
  app.get("/facilitator/supported", async (_req, res) => {
    res.json(await fac.supported());
  });

  app.post("/facilitator/verify", async (req, res) => {
    const { x402Version, paymentPayload, paymentRequirements } = req.body ?? {};
    if (!paymentPayload || !paymentRequirements) return res.status(400).json({ isValid: false, invalidReason: "invalid_request" });
    res.json(await fac.verify(x402Version ?? 1, paymentPayload, paymentRequirements));
  });

  app.post("/facilitator/settle", async (req, res) => {
    const { x402Version, paymentPayload, paymentRequirements } = req.body ?? {};
    if (!paymentPayload || !paymentRequirements) {
      return res.status(400).json({ success: false, errorReason: "invalid_request", transaction: "", network: "" });
    }
    res.json(await fac.settle(x402Version ?? 1, paymentPayload, paymentRequirements));
  });

  return app;
}

const isMain = process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href;

if (isMain) {
  const config = configFromEnv();
  const app = createApp(config);
  app.listen(config.port, config.host, () => {
    console.log(`x402d listening on http://${config.host}:${config.port}`);
    console.log(`  x402 version: ${config.version}, networks: ${config.networks.join(",")}`);
    console.log(`  facilitator: ${config.facilitatorUrl ?? "built-in mock (/facilitator)"}`);
    console.log(`  service1 (0.001 USDC) -> ${config.payTo}`);
    console.log(`  service2 (0.01 USDC)  -> ${config.payTo2}`);
  });
}
