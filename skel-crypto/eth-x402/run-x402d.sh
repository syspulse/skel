#!/bin/bash
# x402d: x402 test server (TypeScript): paid APIs + mock facilitator
#
#   GET /api/v1/x402/service1     0.001 USDC
#   GET /api/v1/x402/service2     0.01 USDC
#   GET /api/v1/x402/discovery/resources
#   /facilitator/{supported,verify,settle}
#
# Environment:
#   PORT=4021 HOST=0.0.0.0
#   X402_VERSION=both|1|2           (def: both)
#   NETWORKS=base-sepolia[,base]    (def: base-sepolia)
#   PAY_TO=0x...  PAY_TO_2=0x...    payTo addresses of service1/service2
#   FACILITATOR_URL=                remote facilitator (def: built-in mock)
#
# Usage:
#   ./run-x402d.sh
#   PORT=4022 X402_VERSION=2 NETWORKS=base-sepolia,base ./run-x402d.sh
#   ./run-x402d.sh test             run x402d tests
#
CWD=`echo $(dirname $(readlink -f $0))`
cd $CWD/x402d

if [ ! -d node_modules ]; then
   >&2 echo "installing dependencies..."
   npm install || exit 1
fi

case "$1" in
  test) exec npm test ;;
  typecheck) exec npm run typecheck ;;
  *) exec npx tsx src/server.ts "$@" ;;
esac
