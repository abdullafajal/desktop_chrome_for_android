#!/usr/bin/env bash
# Builds the Linux system the Desktop Chrome app runs: Debian (arm64) with Chromium, a
# VNC display server and a window manager. Run on an arm64 Linux machine with docker.
# Output: rootfs-arm64.tar.gz (no hard links, numeric owners).
set -euo pipefail
OUT=${1:-rootfs-arm64.tar.gz}
NAME=desk-rootfs-$$

docker rm -f "$NAME" >/dev/null 2>&1 || true
docker run --name "$NAME" --platform linux/arm64 debian:trixie bash -euxc '
  export DEBIAN_FRONTEND=noninteractive
  apt-get update
  apt-get install -y --no-install-recommends \
    chromium tigervnc-standalone-server xkb-data x11-xkb-utils \
    fonts-noto-core fonts-noto-color-emoji fonts-droid-fallback fonts-liberation2 fonts-dejavu-core \
    ca-certificates tzdata xdg-utils
  apt-get install -y --no-install-recommends matchbox-window-manager \
    || apt-get install -y --no-install-recommends openbox
  chromium --version
  Xvnc -version 2>&1 | head -1 || true

  # Smaller: docs, man pages, caches, other locales of system tools.
  apt-get clean
  rm -rf /var/lib/apt/lists/* /var/cache/* /usr/share/doc/* /usr/share/man/* /usr/share/info/* \
         /usr/share/lintian /usr/share/icons/*/256x256 /usr/share/icons/*/512x512
  find /usr/share/locale -mindepth 1 -maxdepth 1 ! -name "en*" ! -name "locale.alias" -exec rm -rf {} +
  mkdir -p /root/.config /root/Downloads /opt/desk
  chmod 1777 /tmp
'

rm -rf root raw.tar
docker export "$NAME" > raw.tar
docker rm -f "$NAME" >/dev/null
mkdir root
sudo tar -xpf raw.tar -C root --numeric-owner
rm raw.tar
sudo rm -rf root/dev/* root/proc/* root/sys/* root/run/* root/.dockerenv
sudo rm -f root/etc/resolv.conf root/etc/hosts root/etc/hostname
echo "desktop" | sudo tee root/etc/hostname >/dev/null
sudo du -sh root
sudo tar --hard-dereference --numeric-owner -czf "$OUT" -C root .
sudo chown "$(id -u):$(id -g)" "$OUT"
sudo rm -rf root
ls -la "$OUT"
