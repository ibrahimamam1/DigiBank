#!/usr/bin/env bash
# One-time VPS bootstrap. Run as root on a fresh Ubuntu 22.04/24.04 server:
#   bash server-setup.sh
set -euo pipefail

DEPLOY_USER=deploy
APP_DIR=/opt/digibank

apt-get update && apt-get upgrade -y
apt-get install -y nginx certbot python3-certbot-nginx ufw fail2ban curl

# Docker (official convenience script)
curl -fsSL https://get.docker.com | sh

# Deploy user (used by GitHub Actions)
id "$DEPLOY_USER" &>/dev/null || adduser --disabled-password --gecos "" "$DEPLOY_USER"
usermod -aG docker "$DEPLOY_USER"
mkdir -p "/home/$DEPLOY_USER/.ssh" "$APP_DIR"
touch "/home/$DEPLOY_USER/.ssh/authorized_keys"
chmod 700 "/home/$DEPLOY_USER/.ssh"
chmod 600 "/home/$DEPLOY_USER/.ssh/authorized_keys"
chown -R "$DEPLOY_USER:$DEPLOY_USER" "/home/$DEPLOY_USER/.ssh" "$APP_DIR"

# Firewall: SSH + HTTP/HTTPS only
ufw default deny incoming
ufw default allow outgoing
ufw allow OpenSSH
ufw allow 'Nginx Full'
ufw --force enable

systemctl enable --now fail2ban nginx

echo "Done. Next: add your public SSH key to /home/$DEPLOY_USER/.ssh/authorized_keys"
