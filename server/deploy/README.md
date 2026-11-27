# Deploying the sync server

The server is one jar behind Caddy, which provides HTTPS for `api-mellow.olyxit.com`.

## Before the first deploy

1. **Oracle Cloud:** in the VM's subnet security list, allow inbound TCP 80 and 443 from `0.0.0.0/0`.
2. **DNS:** `api-mellow.olyxit.com` must point at the VM's public IP. If the record is proxied by
   Cloudflare (orange cloud), switch it to **DNS only** so Caddy can obtain its certificate. A
   proxied record with no certificate on the VM answers with HTTP 525.

## Deploy

```bash
server/deploy/deploy.sh ubuntu@<vm-address>
```

This builds `server-all.jar`, copies it with the service and Caddy files, and runs `setup-vm.sh`
on the VM, which installs Java 17 and Caddy, opens ports 80 and 443 in the VM's own firewall and
starts the `mellow-sync` service on port 8081. Run it again to ship a new build.

`setup-vm.sh` appends the block from `Caddyfile` to `/etc/caddy/Caddyfile` if it is not already
there, leaving other sites alone. The previous file is kept as `Caddyfile.before-mellow`.

## Data and logs

- Database: `/var/lib/mellow/mellow.db` (SQLite). Back up this one file.
- Logs: `journalctl -u mellow-sync -f`

## Push reminders (optional)

Copy a Firebase service-account key to `/opt/mellow/service-account.json` (owner `mellow`, mode
600) and restart the service. Without it the server syncs but does not push reminders. Never
commit that key.
