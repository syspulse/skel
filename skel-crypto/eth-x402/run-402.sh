#!/bin/bash
# x402 buyer client (Client402 CLI)
#
# NOTE: command must be the first argument (standard skel App design)
#
# Examples:
#   ./run-402.sh list --uri=http://localhost:4021
#   ./run-402.sh pay service://service1 0.01 --uri=http://localhost:4021 --from=sk://X402_SK
#   ./run-402.sh pay addr://0x857b06519E91e3A54538791bDbb0E22373e36b66 0.01 --uri=http://localhost:4021 --from=sk://X402_SK
#   ./run-402.sh get http://localhost:4021/api/v1/x402/service1 --from=sk://X402_SK --max=0.01
#   ./run-402.sh probe http://localhost:4021/api/v1/x402/service1
#   ./run-402.sh list --uri=coinbase:// --limit=20
#   ./run-402.sh pay service://service1 0.01 --uri=http://localhost:4021 --from=sk://random
#   ./run-402.sh supported --uri=http://localhost:4021
#
# --from:  sk://<0x64hex> | sk://<ENV_VAR with private key> | sk://random (ad hoc key) (the same syntax as AppEvm / run-evm.sh)
# --chain: base_sepolia (def) | base | eip155:8453 | 'base,base_sepolia' | any  (base-sepolia is also accepted)
#
export CWD=`echo $(dirname $(readlink -f $0))`

# bloop is used by default (APP_EXEC=sbt to use sbt)
export APP_EXEC=${APP_EXEC:-bloop}

t=$CWD;
APP=`basename "$t"`
CONF=`echo $APP | awk -F"-" '{print $2}'`

export SITE=${SITE:-$CONF}

MAIN=io.syspulse.skel.pay.x402.App

>&2 echo "app: $APP"
>&2 echo "site: $SITE"
>&2 echo "main: $MAIN"

exec $CWD/../../run-app.sh $APP $MAIN "$@"
