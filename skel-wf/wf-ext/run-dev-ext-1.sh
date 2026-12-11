#!/bin/bash
#
# Ful Dev env
#

source ~/prj/hacken/extractor/ext2/auth/env.dev

export DB_USER=$DB_USER_EXT
export DB_PASS=$DB_PASS_EXT
export DB_DATABASE=$DB_DATABASE_EXT
export DB_URL=$DB_URL_EXT

export ACCESS_TOKEN_TEMPORAL=`cat ACCESS_TOKEN_TEMPORAL`

DATASTORE=${DATASTORE:-postgres://}

export TEMPORAL_URL=https://temporal.hacken.dev

echo TEMPORAL_GRPC=$TEMPORAL_GRPC
echo TEMPORAL_URL=$TEMPORAL_URL
echo ACCESS_TOKEN_TEMPORAL=$ACCESS_TOKEN_TEMPORAL

ELASTIC_INDEX="detector-alert-search"

echo ELASTIC_URI=$ELASTIC_URI
echo ELASTIC_USER=$ELASTIC_USER
echo ELASTIC_PASS=$ELASTIC_PASS
echo ELASTIC_INDEX=$ELASTIC_INDEX

exec ./run-wf.sh \
   --conf=conf/application-dev.conf \
   --jwt.uri=https://auth.dev.extractor.live/realms/hacken/.well-known/openid-configuration \
   --datastore="$DATASTORE" \
   --elastic.uri="${ELASTIC_URI}" \
   "$@"
