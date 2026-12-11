#!/bin/bash
# Get Event / Alert by Elastic _id (`{did}:{eid}`).
#   ./wf-event-get.sh <id>
#   ./wf-event-get.sh 22587:e-one
#   OID=490 ./wf-event-get.sh 22587:e-one
ID=${1:-}
OID=${OID:-490}

SERVICE_URI=${SERVICE_URI:-http://127.0.0.1:8080/api/v1/wf/ext}
ACCESS_TOKEN=${ACCESS_TOKEN-`cat ACCESS_TOKEN 2>/dev/null`}

if [[ -z "$ID" ]]; then
  >&2 echo "usage: $0 <elastic-id>   # GET /event/{did}:{eid}"
  exit 1
fi

URL="$SERVICE_URI/event/${ID}"
[[ -n "$OID" ]] && URL="${URL}?oid=${OID}"

>&2 echo "URL: $URL"
curl -S -s -D /dev/stderr -X GET -H 'Content-Type: application/json' -H "Authorization: Bearer $ACCESS_TOKEN" "$URL"
