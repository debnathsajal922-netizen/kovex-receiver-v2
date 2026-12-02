#!/usr/bin/env bash
set -e
mkdir -p keystore
if [ -f "keystore/kovex-release.jks" ]; then
  echo "Permanent keystore already exists at keystore/kovex-release.jks"
  exit 0
fi
PASS="KovexRx$(date +%s)Studio"
keytool -genkeypair -v   -keystore keystore/kovex-release.jks   -keyalg RSA -keysize 2048 -validity 10000   -alias kovex_rx_key   -storepass "$PASS" -keypass "$PASS"   -dname "CN=SAJAL DEBNATH, OU=Kovex Studio, O=Kovex Studio, L=Siliguri, ST=West Bengal, C=IN"

cat << PROPS > keystore/keystore.properties
storePassword=$PASS
keyPassword=$PASS
keyAlias=kovex_rx_key
PROPS
echo "SUCCESS: Release Keystore created for SAJAL DEBNATH (Kovex Studio)."
