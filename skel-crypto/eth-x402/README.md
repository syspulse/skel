# eth-x402

x402 payment flow (buyer side) and a test server.

- Module: `eth-x402`, package `io.syspulse.skel.pay.x402`
- Spec: <https://docs.x402.org/introduction>, <https://github.com/x402-foundation/x402>
- Supported: x402 v1 and v2, scheme `exact` on EVM (EIP-3009 `TransferWithAuthorization`, e.g. USDC)
- Not supported: Permit2, non-EVM schemes (Solana etc.)

Components:

| Component | Description |
|-----------|-------------|
| `Client402` | Async HTTP client (on `skel-core` `HTTP.scala`): handles HTTP 402, signs payment and retries |
| `App` (`run-402.sh`) | CLI |
| `x402d` (`run-x402d.sh`) | TypeScript test server: paid APIs + mock facilitator |

## Start

```bash
# test server (installs npm dependencies on the first run)
./run-x402d.sh

# client: command must be the FIRST argument
./run-402.sh list --uri=http://localhost:4021
```

## CLI

```
./run-402.sh <command> [params] [options]
```

| Command | Description |
|---------|-------------|
| `list [filter]` | List x402 resources (discovery) |
| `pay <target> <amount>` | Pay for a resource. `<amount>` is the **max price** in USDC (payment is refused if the server asks for more) |
| `get <url>` | Request URL and pay if HTTP 402 is returned |
| `probe <url>` | Show payment requirements without paying |
| `supported` | Facilitator supported schemes/networks |
| `verify <url>` or `verify <payload> <requirements>` | Facilitator verify |
| `settle <url>` or `settle <payload> <requirements>` | Facilitator settle |

`pay` targets:

- `service://<name>` - service name resolved with discovery (`--uri`)
- `addr://0x...` - resource which is paid to this address
- `https://...` - direct URL

Options:

| Option | Description |
|--------|-------------|
| `--uri=` | Server: `http://host:port`, `https://host/path` or `coinbase://` (Coinbase CDP Bazaar discovery) |
| `--from=` | Wallet (same syntax as `run-evm.sh`): `sk://<0x64hex>`, `sk://<ENV_VAR>`, `sk://random` (ad hoc key, printed to stderr), `addr://0x..` (cannot sign) |
| `--chain=` | `base_sepolia` (default), `base`, `eip155:8453`, `base,base_sepolia`, `any` (`base-sepolia` is also accepted) |
| `--max=` | Max price in USDC for `get` |
| `--x402=` | Protocol version: `auto` (default, prefers v2), `1`, `2` |
| `--facilitator=` | Facilitator URL (default: `<uri>/facilitator`, else `https://x402.org/facilitator`) |
| `--method=`, `--data=`, `--header=` | HTTP method, body (`file://` supported), headers `Name:Value,Name2:Value2` |
| `--limit=` | Max discovered resources (default 100) |
| `--timeout=` | HTTP timeout, msec |
| `--format=` | `body` (default) or `json` |

Payment details are printed to stderr, response body to stdout.

## Examples: local x402d

```bash
./run-x402d.sh        # service1: 0.001 USDC, service2: 0.01 USDC

export X402_SK=0xac0974bec39a17e36ba4a6b4d238ff944bacb478cbed5efcae784d7bf4f2ff80   # test key (Hardhat #0)

# list services
./run-402.sh list --uri=http://localhost:4021

# payment requirements without paying
./run-402.sh probe http://localhost:4021/api/v1/x402/service1

# pay by service name, max price 0.01 USDC
./run-402.sh pay service://service1 0.01 --uri=http://localhost:4021 --from=sk://X402_SK

# pay by address
./run-402.sh pay addr://0x857b06519E91e3A54538791bDbb0E22373e36b66 0.01 --uri=http://localhost:4021 --from=sk://X402_SK

# pay with ad hoc key (x402d mock facilitator does not check balances)
./run-402.sh pay service://service1 0.01 --uri=http://localhost:4021 --from=sk://random

# pay URL, full result as JSON
./run-402.sh get http://localhost:4021/api/v1/x402/service1 --from=sk://X402_SK --max=0.01 --format=json

# force protocol version
./run-402.sh pay service://service1 0.01 --uri=http://localhost:4021 --from=sk://X402_SK --x402=1

# facilitator
./run-402.sh supported --uri=http://localhost:4021
./run-402.sh verify http://localhost:4021/api/v1/x402/service1 --uri=http://localhost:4021 --from=sk://X402_SK
./run-402.sh settle http://localhost:4021/api/v1/x402/service1 --uri=http://localhost:4021 --from=sk://X402_SK
```

## Example: Base Sepolia (x402.vercel.app)

<https://x402.vercel.app/protected> is a hosted x402 v2 service on Base Sepolia (0.01 USDC). See also the
[CDP buyer quickstart](https://docs.cdp.coinbase.com/x402/buyer/quickstart).

```bash
# 1. requirements (no payment): exact / eip155:84532 / amount 10000 / USDC 0x036CbD53842c5426634e7929541eC2318f3dCF7e
./run-402.sh probe https://x402.vercel.app/protected

# 2. generate a wallet: address and private key are printed to stderr (the request fails: wallet is not funded)
./run-402.sh get https://x402.vercel.app/protected --from=sk://random

# 3. fund the address with Base Sepolia USDC (>= 0.01): https://faucet.circle.com (ETH is not needed, facilitator pays gas)
export X402_SK=0x<printed private key>

# 4. pay (price is exactly 0.01, so --max must be >= 0.01)
./run-402.sh get https://x402.vercel.app/protected --from=sk://X402_SK --max=0.01

# 5. pay with pay command:
./run-402.sh pay https://x402.vercel.app/protected 0.01 --from=sk://X402_SK

```

On success: `paid: 0.01 (10000 atomic) eip155:84532 -> 0x2096...: tx=0x...`. Check the transaction on
<https://sepolia.basescan.org>.

Only the `exact`/EVM option is used; the Solana option in the same response is ignored.

## Example: Coinbase Bazaar discovery

```bash
# list services (mainnet Base resources, use --limit to page)
./run-402.sh list --uri=coinbase:// --limit=20
./run-402.sh list weather --uri=coinbase:// --limit=100

# pay a discovered service (REAL USDC on Base mainnet!)
./run-402.sh pay service://quote 0.01 --uri=coinbase:// --chain=base --from=sk://X402_SK
```

Discovered resources are mostly on Base mainnet, so `--chain=base` is required (default is `base_sepolia`).
`service://` is matched within the first `--limit` resources only.

## Example: x402d with the real facilitator

```bash
FACILITATOR_URL=https://x402.org/facilitator PAY_TO=0x<your testnet address> ./run-x402d.sh
./run-402.sh pay service://service1 0.01 --uri=http://localhost:4021 --from=sk://X402_SK
```

This moves real testnet USDC to `PAY_TO`; the wallet must be funded on Base Sepolia.

## x402d

TypeScript (express + viem), directory `x402d`.

| Endpoint | Description |
|----------|-------------|
| `GET /api/v1/x402/service1` | Paid, 0.001 USDC |
| `GET /api/v1/x402/service2` | Paid, 0.01 USDC |
| `GET /api/v1/x402/free` | Free |
| `GET /api/v1/x402/discovery/resources` | Discovery (Bazaar format) |
| `GET /facilitator/supported`, `POST /facilitator/verify`, `POST /facilitator/settle` | Mock facilitator: verifies EIP-3009 signature, amount, recipient, validity window and nonce replay. Settlement is simulated (no chain, no funds) |
| `GET /health` | Health |

Environment:

| Variable | Default | Description |
|----------|---------|-------------|
| `PORT`, `HOST` | `4021`, `0.0.0.0` | Listen |
| `X402_VERSION` | `both` | `1`, `2` or `both` (v2 in `PAYMENT-REQUIRED` header, v1 in body) |
| `NETWORKS` | `base-sepolia` | `base-sepolia[,base]` |
| `PAY_TO`, `PAY_TO_2` | spec example addresses | payTo of service1 / service2 |
| `FACILITATOR_URL` | built-in mock | Remote facilitator |

```bash
PORT=4022 X402_VERSION=2 NETWORKS=base-sepolia,base ./run-x402d.sh
./run-x402d.sh test        # x402d tests
./run-x402d.sh typecheck
```

## Tests

```bash
sbt eth_x402/test
```

- Unit and buyer-flow tests use an in-JVM mock x402 server (v1, v2, both; multiple chains; replay, tampering, caps, concurrency)
- `X402dIntegrationSpec` runs the flows against the real `x402d`: it starts it automatically if `npm install` was done in
  `x402d` (or uses `X402D_URL`), otherwise the tests are canceled
- Keys: Hardhat test keys and keys generated with `Eth.scala`

## Troubleshooting

- `Unknown command: ...` - the command must be the first argument: `./run-402.sh pay ... --uri=...`
- `payment rejected: ...` - reason is returned by the server/facilitator (e.g. wallet is not funded)
- `no payment options on chain ...` - server offers another network: use `--chain=`
- `price ... exceeds max amount ...` - increase `<amount>` / `--max`
- `site: local` / `application-local.conf not found` - `SITE` env selects `conf/application-<SITE>.conf`; copy `conf/application-x402.conf`
