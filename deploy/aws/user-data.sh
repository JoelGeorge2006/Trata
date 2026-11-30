#!/bin/bash
# EC2 user data (Amazon Linux 2023). Installs Docker + compose, mounts the data EBS volume at /srv/trata.
set -euxo pipefail
dnf install -y docker
systemctl enable --now docker
mkdir -p /usr/local/lib/docker/cli-plugins
curl -fsSL "https://github.com/docker/compose/releases/latest/download/docker-compose-linux-$(uname -m)" \
  -o /usr/local/lib/docker/cli-plugins/docker-compose
chmod +x /usr/local/lib/docker/cli-plugins/docker-compose
usermod -aG docker ec2-user

# Data volume: the second EBS disk (attached as /dev/sdf, shows up as nvme1n1 on Nitro). Format only if empty.
for i in $(seq 1 30); do { [ -b /dev/nvme1n1 ] || [ -b /dev/xvdf ]; } && break; sleep 2; done
DEV=""; [ -b /dev/xvdf ] && DEV=/dev/xvdf; [ -b /dev/nvme1n1 ] && DEV=/dev/nvme1n1
if [ -n "$DEV" ]; then
  blkid "$DEV" || mkfs.xfs "$DEV"
  mkdir -p /srv/trata
  UUID=$(blkid -s UUID -o value "$DEV")
  grep -q "$UUID" /etc/fstab || echo "UUID=$UUID /srv/trata xfs defaults,nofail 0 2" >> /etc/fstab
  mount -a
fi
mkdir -p /srv/trata/{data/audio,hf-cache,caddy,app}
