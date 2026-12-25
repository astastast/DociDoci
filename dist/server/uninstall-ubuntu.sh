#!/bin/sh
#
# Removes the DocFetcher server systemd service installed by install-ubuntu.sh.
#
#     sudo ./uninstall-ubuntu.sh [--purge]
#
# --purge  also delete the program files, the service user, and the index
#          data directory (/var/lib/docfetcher-server). Without it, the
#          indexes and program files are left in place.

set -eu

APP_DIR=/opt/docfetcher-server
DATA_DIR=/var/lib/docfetcher-server
SERVICE_USER=docfetcher
SERVICE_NAME=docfetcher-server
UNIT_FILE=/etc/systemd/system/${SERVICE_NAME}.service

PURGE=0
[ "${1:-}" = "--purge" ] && PURGE=1

if [ "$(id -u)" -ne 0 ]; then
	echo "This script must be run as root (use sudo)." >&2
	exit 1
fi

systemctl disable --now "$SERVICE_NAME" 2>/dev/null || true
rm -f "$UNIT_FILE"
systemctl daemon-reload

if [ "$PURGE" -eq 1 ]; then
	rm -rf "$APP_DIR"
	rm -rf "$DATA_DIR"
	if id "$SERVICE_USER" >/dev/null 2>&1; then
		userdel "$SERVICE_USER" 2>/dev/null || true
	fi
	echo "DocFetcher server fully removed."
else
	echo "Service removed. Program files ($APP_DIR) and indexes ($DATA_DIR) kept."
	echo "Re-run with --purge to delete them too."
fi
