#!/bin/bash

export DB_USER=workflow_user
export DB_PASS=workflow_pass
export DB_DATABASE=${DB_DATABASE:-workflow_db}

export ELASTIC_USER=admin
export ELASTIC_PASS=Abcd_1234#

DATASTORE=${DATASTORE:-postgres://postgres0}

exec ./run-wf.sh \
   --jwt.uri=https://auth.dev.extractor.live/realms/hacken/.well-known/openid-configuration \
   --datastore="$DATASTORE" \
   --engine.uri="temporal://" \
   --engine.url="http://localhost:8233" \
   --elastic.uri="http://localhost:9200" \
   "$@"
