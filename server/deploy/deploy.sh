#!/usr/bin/env bash
# Builds the server and installs it on the VM.   Usage: server/deploy/deploy.sh ubuntu@<vm-address>
set -euo pipefail
target="${1:?Usage: server/deploy/deploy.sh user@host}"
cd "$(dirname "$0")/../.."

./gradlew :server:buildFatJar
ssh "$target" 'mkdir -p ~/mellow-deploy'
scp server/build/libs/server-all.jar server/deploy/mellow-sync.service server/deploy/Caddyfile server/deploy/setup-vm.sh "$target":mellow-deploy/
ssh -t "$target" 'sudo bash ~/mellow-deploy/setup-vm.sh'
echo "Checking the public URL..."
curl -fsS https://api-mellow.olyxit.com/health && echo " <- live"
