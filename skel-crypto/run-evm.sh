#!/bin/bash                                                                                                                                                                                            
#
>&2 echo "--------------------------------------------------------------------------"
>&2 echo "JCE BC Security Exception fix:"
>&2 echo "File: $JAVA_HOME/jre/lib/security/java.security"
>&2 echo " security.provider.10=org.bouncycastle.jce.provider.BouncyCastleProvider"
>&2 echo ""
>&2 echo "Copy bcprov-jdk15on-1.65.01.jar to $PWD/lib"
>&2 echo "--------------------------------------------------------------------------"

export CWD=`echo $(dirname $(readlink -f $0))`
#cd $CWD

# t=`pwd`
t=$CWD;
APP=`basename "$t"`
CONF=`echo $APP | awk -F"-" '{print $2}'`

export SITE=${SITE:-$CONF}

MAIN=io.syspulse.skel.crypto.tool.AppEvm

>&2 echo "app: $APP"
>&2 echo "site: $SITE"
>&2 echo "main: $MAIN"

APP_EXEC=bloop exec "${CWD}/../run-app.sh" "$APP" "$MAIN" "$@"
