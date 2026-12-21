#!/bin/sh
set -eu
umask 077
export AIES_CONTACT_KEY="$(cat /run/secrets/contact)"
export AIES_CONFIG_MASTER_KEY="$(cat /run/secrets/master)"
test -n "$AIES_CONTACT_KEY" && test -n "$AIES_CONFIG_MASTER_KEY" || exit 1
java -cp . ProtectOffline /run/secrets/appinput > /tmp/aies-protected.properties
export SPRING_CONFIG_ADDITIONAL_LOCATION=file:/tmp/aies-protected.properties
exec sh start.sh
