#!/bin/sh
set -eu
export AIES_CONFIG_MASTER_KEY="$(cat /run/aies/master)"
export AIES_CONTACT_KEY="$(cat /run/aies/contact)"
test -n "$AIES_CONFIG_MASTER_KEY" && test -n "$AIES_CONTACT_KEY" || exit 1
exec java -jar /app/aies-server-1.0.0.jar
