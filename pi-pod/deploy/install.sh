#!/usr/bin/env bash
# Installs the footpod on a Raspberry Pi and starts it on boot. Run from the repo: ./deploy/install.sh
set -euo pipefail

dir="$(cd "$(dirname "$0")/.." && pwd)"
user="$(id -un)"

echo "Installing in $dir for $user"
sudo apt-get install -y python3-venv bluez
python3 -m venv "$dir/.venv"
"$dir/.venv/bin/pip" install --upgrade pip
"$dir/.venv/bin/pip" install -e "$dir"

# The bluetooth group may talk to BlueZ over D-Bus.
sudo usermod -aG bluetooth "$user"

sed -e "s|@USER@|$user|g" -e "s|@DIR@|$dir|g" "$dir/deploy/treadpod-pod.service" \
  | sudo tee /etc/systemd/system/treadpod-pod.service > /dev/null
sudo systemctl daemon-reload
sudo systemctl enable --now treadpod-pod

echo "Done. Follow the log with: journalctl -u treadpod-pod -f"
