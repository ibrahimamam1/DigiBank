# Deployment guide

How DigiBank is built, deployed and operated in production, with the procedures needed to set it up from scratch, deploy, roll back and troubleshoot.

Live instance: <https://digibank.site>

Server-side files referenced below live in [`infra/vps/`](../infra/vps/): `server-setup.sh`, `docker-compose.prod.yml` and `nginx-digibank.conf`.

## 1. Architecture

```mermaid
flowchart LR
  U["Browser"] -->|"HTTPS 443"| N["Host Nginx<br/>TLS (Let's Encrypt)"]
  N -->|"127.0.0.1:8080"| F["frontend container<br/>Nginx + React build"]
  F -->|"backend:8080"| B["backend container<br/>Spring Boot + ONNX Runtime"]
  B --> P[("Neon PostgreSQL")]
  B --> R[("Aiven Valkey (Redis)")]
```

| Component | Where it runs | Role |
|---|---|---|
| Host Nginx | EC2 instance (systemd) | TLS termination, HTTP to HTTPS redirect, public entry point |
| `frontend` | Docker container | Serves the React build; routes `/api/` and the SSE stream to the backend |
| `backend` | Docker container | Spring Boot 4 / Java 21 API, Flyway migrations, ONNX fraud scoring |
| PostgreSQL | Neon (managed) | Ledger and application data |
| Redis (Valkey) | Aiven (managed) | Sliding-window features for fraud scoring |
| Images | GitHub Container Registry | `ghcr.io/ibrahimamam1/digibank-backend` and `-frontend` |
| DNS | Domain registrar (or Cloudflare) | `digibank.site` and `www.digibank.site` (A records) point to the server's Elastic IP |

Only ports 22, 80 and 443 are reachable from the internet. The frontend container listens on `127.0.0.1:8080` only, and the backend has no published port: it is reachable only from the frontend container over the Docker network.

## 2. CI/CD pipeline

Defined in `.github/workflows/ci-cd.yml`.

| Job | Trigger | What it does |
|---|---|---|
| `backend-test` | push, pull request | Java 21, `mvn verify` (checkstyle + tests) with Postgres and Redis service containers |
| `frontend-test` | push, pull request | `npm ci`, lint, tests, production build |
| `ml-test` | push, pull request | Installs `ml/requirements.txt`, runs `pytest` |
| `docker-build` | after the three test jobs | Builds backend and frontend images; pushes to GHCR (tags `latest` and the commit SHA) on pushes to `main` only |
| `deploy` | push to `main`, only if variable `DEPLOY_ENABLED=true` | Connects to the server over SSH, pulls the new images and restarts the stack |

Repository configuration (Settings > Secrets and variables > Actions):

| Name | Type | Value |
|---|---|---|
| `VPS_HOST` | secret | Server public IP |
| `VPS_USER` | secret | `deploy` |
| `VPS_SSH_KEY` | secret | Private key of the dedicated deploy key pair |
| `DEPLOY_ENABLED` | variable | `true` to enable the `deploy` job |

The pipeline updates the images but does **not** copy `docker-compose.prod.yml` or `.env` to the server. After changing either file, copy it manually (see section 4.6).

## 3. Server prerequisites

- AWS EC2 instance, Ubuntu 24.04 LTS (x86_64), `t3.small` (2 GB RAM), 20 GiB gp3 volume
- Elastic IP attached to the instance, so the address survives restarts
- Security group inbound rules: 22 (SSH), 80 (HTTP), 443 (HTTPS)
- A domain name with A records (`@` and `www`) pointing to the Elastic IP

The same procedure works on any Ubuntu VPS (Contabo, Hetzner, ...).

## 4. First-time server setup

### 4.1 Bootstrap

Copy and run the setup script as root (or with `sudo`) on the fresh server:

```bash
scp -i <key>.pem infra/vps/server-setup.sh ubuntu@<server-ip>:~
ssh -i <key>.pem ubuntu@<server-ip>
sudo bash server-setup.sh
```

The script installs Docker, Nginx, Certbot, UFW and fail2ban, opens only SSH and Nginx in the firewall, and creates the `deploy` user (member of the `docker` group) and the `/opt/digibank` directory.

### 4.2 Swap and SSH hardening

The instance has only 2 GB of RAM, so add a swap file:

```bash
sudo fallocate -l 2G /swapfile && sudo chmod 600 /swapfile
sudo mkswap /swapfile && sudo swapon /swapfile
echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
```

Check that password logins are disabled and block root logins:

```bash
echo "PermitRootLogin no" | sudo tee /etc/ssh/sshd_config.d/01-hardening.conf
sudo sshd -t && sudo systemctl reload ssh
sudo sshd -T | grep -Ei "passwordauthentication|permitrootlogin"   # both must say "no"
```

Keep one SSH session open while doing this and test a new login before closing it.

### 4.3 Deploy key for GitHub Actions

On your machine:

```bash
ssh-keygen -t ed25519 -f deploy_key -C "github-actions" -N ""
```

Append `deploy_key.pub` to `/home/deploy/.ssh/authorized_keys` on the server, then test:

```bash
ssh -i deploy_key deploy@<server-ip> "docker ps"
```

Store the private key as the `VPS_SSH_KEY` secret and delete the local copy.

### 4.4 Application files

As `deploy`, in `/opt/digibank`:

1. Copy `docker-compose.prod.yml` there (see 4.6).
2. Create `.env` (section 5) and restrict it: `chmod 600 .env`.
3. Authenticate to GHCR with a token that has only the `read:packages` scope:
   ```bash
   echo "<token>" | docker login ghcr.io -u ibrahimamam1 --password-stdin
   ```
4. Start the stack:
   ```bash
   docker compose -f docker-compose.prod.yml pull
   docker compose -f docker-compose.prod.yml up -d
   ```

### 4.5 Nginx and HTTPS

Install the site configuration (it uses `digibank.site`; replace the domain if yours differs), then request the certificate:

```bash
sudo cp nginx-digibank.conf /etc/nginx/sites-available/digibank
sudo ln -sf /etc/nginx/sites-available/digibank /etc/nginx/sites-enabled/digibank
sudo rm -f /etc/nginx/sites-enabled/default
```

On the very first install, the certificate files do not exist yet, so Nginx cannot load the final configuration. Issue the certificate first with a plain port-80 server block (`server_name <domain> www.<domain>;` proxying to `127.0.0.1:8080`), run `sudo certbot certonly --nginx -d <domain> -d www.<domain>`, and then replace the file with `nginx-digibank.conf`:

```bash
sudo nginx -t && sudo systemctl reload nginx
sudo certbot renew --dry-run
```

Certbot installs a scheduled task that renews the certificate automatically.

The host Nginx forwards everything to the frontend container, which does the routing. Two details matter:

- The SSE stream (`/api/v1/events/stream`) has buffering disabled and a one-hour read timeout. Without that, the UI shows "SSE Reconnecting".
- Only `/actuator/health` is public; other `/actuator/` paths return 404.

### 4.6 Updating server-side files

```bash
scp -i deploy_key infra/vps/docker-compose.prod.yml deploy@<server-ip>:/opt/digibank/
ssh -i deploy_key deploy@<server-ip> \
  "cd /opt/digibank && docker compose -f docker-compose.prod.yml up -d --remove-orphans"
```

### 4.7 Changing the domain name

1. Create the A records (`@` and `www`) for the new domain pointing to the Elastic IP, and check them with `getent hosts <new-domain>`.
2. Point the current Nginx site to the new name, reload, and issue the certificate:
   ```bash
   sudo sed -i -E 's/^(\s*server_name\s+).*;/\1<new-domain> www.<new-domain>;/' /etc/nginx/sites-available/digibank
   sudo nginx -t && sudo systemctl reload nginx
   sudo certbot certonly --nginx -d <new-domain> -d www.<new-domain>
   ```
3. Replace the site file with the updated `nginx-digibank.conf` (certificate paths use `/etc/letsencrypt/live/<new-domain>/`), then `sudo nginx -t && sudo systemctl reload nginx`.
4. Check `https://<new-domain>` in the browser, then remove the old DNS record and, later, the old certificate (`sudo certbot delete --cert-name <old-domain>`).

## 5. Configuration

`/opt/digibank/.env` is read by the backend container. It is never committed. Variable names:

| Variable | Purpose |
|---|---|
| `POSTGRES_URL`, `POSTGRES_USER`, `POSTGRES_PASSWORD` | JDBC connection to Neon (SSL required) |
| `REDIS_URL` | Connection to Aiven Valkey (`rediss://`) |
| `JWT_SECRET` | HS256 signing key, at least 32 bytes (`openssl rand -hex 32`) |
| `CORS_ALLOWED_ORIGINS` | Allowed browser origins |
| `COOKIE_SECURE`, `COOKIE_CROSS_ORIGIN` | Cookie attributes (`COOKIE_SECURE=true` requires HTTPS) |
| `DB_POOL_SIZE` | Connection pool size (5 is enough for Neon's limits) |
| `JAVA_TOOL_OPTIONS` | Optional, for example `-Xmx512m` to cap the JVM heap on a 2 GB server |

The frontend image is built without `VITE_API_BASE_URL`, so the browser calls `/api` on the same domain.

## 6. Everyday operations

### Deploy

Push or merge to `main`. When all jobs are green the `deploy` job updates the server. Manual deploy, if needed:

```bash
cd /opt/digibank
docker compose -f docker-compose.prod.yml pull
docker compose -f docker-compose.prod.yml up -d --remove-orphans
docker image prune -f
```

### Check that it works

```bash
docker compose -f docker-compose.prod.yml ps
curl -s https://<domain>/actuator/health        # {"status":"UP"}
free -h && docker stats --no-stream             # memory and CPU
df -h /                                         # disk space
```

### Logs

| What | Command |
|---|---|
| Backend application logs | `docker compose -f docker-compose.prod.yml logs -f --tail 100 backend` |
| Frontend / internal Nginx logs | `docker compose -f docker-compose.prod.yml logs -f --tail 100 frontend` |
| Host Nginx access and errors | `sudo tail -f /var/log/nginx/access.log /var/log/nginx/error.log` |
| System services | `sudo journalctl -u nginx -u docker -u fail2ban --since "1 hour ago"` |
| SSH login attempts | `sudo journalctl -u ssh --since today` |
| Banned IP addresses | `sudo fail2ban-client status sshd` |

Container logs are rotated by Docker (`max-size: 10m`, `max-file: 3` per service in `docker-compose.prod.yml`), so they cannot fill the disk.

## 7. Rollback

Every image is also tagged with the commit SHA that built it, so a previous version stays available in GHCR.

Preferred: revert the faulty commit (`git revert <sha>`) and push to `main`. The pipeline redeploys the previous behavior with full CI checks.

Fast path, directly on the server (replace `<sha>` with a known-good commit):

```bash
cd /opt/digibank
for s in backend frontend; do
  docker pull ghcr.io/ibrahimamam1/digibank-$s:<sha>
  docker tag  ghcr.io/ibrahimamam1/digibank-$s:<sha> ghcr.io/ibrahimamam1/digibank-$s:latest
done
docker compose -f docker-compose.prod.yml up -d
```

The next push to `main` will deploy the new `latest` again.

Database migrations (Flyway) are **not** rolled back by an image rollback. If the faulty release added a migration, handle the schema change explicitly (write a corrective migration) before or after the rollback.

## 8. Maintenance

| Task | Frequency | How |
|---|---|---|
| OS updates | Monthly | `sudo apt update && sudo apt upgrade -y`, reboot if the kernel changed, then check section 6 |
| Certificate renewal | Automatic | Verify with `sudo certbot renew --dry-run` |
| Disk cleanup | When `df -h /` is above 80% | `docker image prune -af`, `docker system df` |
| Secret rotation | After any suspected leak, and periodically | New value in the provider (Neon / Aiven) or `openssl rand -hex 32` for `JWT_SECRET`, update `.env`, then `docker compose ... up -d` |
| GHCR token | Before it expires | Create a new `read:packages` token and run `docker login ghcr.io` again |

## 9. Troubleshooting

| Symptom | Likely cause | What to do |
|---|---|---|
| `ssh` hangs, then times out | Security group does not allow your current IP | Edit the port 22 rule in the security group |
| Nginx returns 502 | Frontend container down | `docker compose ... ps`, then `logs frontend` |
| Pages load but API calls fail | Backend down or crashing | `docker compose ... logs backend`; check the `.env` values |
| UI shows "SSE Reconnecting" | Proxy buffering or timeout on the stream path | Check the SSE `location` in the host Nginx config (section 4.5) |
| Backend exits with code 137 | Out of memory | Check `free -h` and swap; set `JAVA_TOOL_OPTIONS=-Xmx512m` |
| Slow first request after idle time | Neon compute resuming from suspend | Expected on the free plan; retry |
| `docker pull` denied | GHCR login missing or expired | Repeat the `docker login ghcr.io` step (4.4) |
| Certbot fails with NXDOMAIN or timeout | DNS record missing, or ports 80/443 closed | Check the A record and the security group |

## 10. Security notes

- SSH accepts keys only, root login is disabled, and fail2ban bans repeated failures.
- The firewall (UFW) and the security group allow only ports 22, 80 and 443.
- Containers publish no database or Redis ports; the backend is not published at all.
- Secrets exist only in GitHub Actions secrets and in the server's `.env` (mode 600).
- The deploy user can run Docker but has no `sudo` rights.

## 11. Known limits

- Single server: no redundancy, and a deploy restarts the containers briefly.
- Database and Redis are managed services in other regions, so each request pays a network round trip. Keep them in a region close to the server.
- The AWS free plan has a limited period and credit amount; check the Billing console before it ends.
