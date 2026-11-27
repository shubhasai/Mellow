#!/usr/bin/env bash
# One-time setup, run ON the VM with sudo (Ubuntu or Debian). Safe to run again.
# Expects server-all.jar, mellow-sync.service and Caddyfile next to this script.
set -euo pipefail
cd "$(dirname "$0")"

command -v java >/dev/null && command -v caddy >/dev/null || apt-get update
command -v java >/dev/null || apt-get install -y openjdk-17-jre-headless
command -v caddy >/dev/null || apt-get install -y caddy

id mellow >/dev/null 2>&1 || useradd --system --home /opt/mellow --shell /usr/sbin/nologin mellow
install -d -o mellow -g mellow /opt/mellow /var/lib/mellow
install -o mellow -g mellow -m 644 server-all.jar /opt/mellow/server-all.jar
install -m 644 mellow-sync.service /etc/systemd/system/mellow-sync.service

# Add our site to Caddy without touching sites that are already there.
if ! grep -q "api-mellow.olyxit.com" /etc/caddy/Caddyfile 2>/dev/null; then
  cp -a /etc/caddy/Caddyfile "/etc/caddy/Caddyfile.before-mellow" 2>/dev/null || true
  { echo; cat Caddyfile; } >> /etc/caddy/Caddyfile
fi
caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile >/dev/null

# Oracle's Ubuntu images block everything but SSH in iptables, on top of the cloud security list.
if command -v iptables >/dev/null && ! iptables -C INPUT -p tcp --dport 443 -j ACCEPT 2>/dev/null; then
  iptables -I INPUT 5 -p tcp --dport 80 -j ACCEPT
  iptables -I INPUT 5 -p tcp --dport 443 -j ACCEPT
  command -v netfilter-persistent >/dev/null && netfilter-persistent save || true
fi

systemctl daemon-reload
systemctl enable mellow-sync
systemctl restart mellow-sync
systemctl reload caddy || systemctl restart caddy
sleep 3
curl -fsS http://127.0.0.1:8081/health && echo " <- sync server is up"
