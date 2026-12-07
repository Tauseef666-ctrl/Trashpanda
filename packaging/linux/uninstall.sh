#!/usr/bin/env bash
# Remove the Trashpanda install. Never touches receipts, settings or the desktop Trash.
set -euo pipefail

PREFIX="${TRASHPANDA_PREFIX:-/opt/trashpanda}"
BIN_LINK="${TRASHPANDA_BIN:-/usr/local/bin/trashpanda}"
DESKTOP="${DESKTOP_DIR:-/usr/share/applications}/trashpanda.desktop"
ICON="${ICON_DIR:-/usr/share/icons/hicolor/1024x1024/apps}/trashpanda.png"

if [[ "$(id -u)" -ne 0 ]]; then
    echo "error: run with sudo" >&2
    exit 1
fi

case "$PREFIX" in
    /|/usr|/usr/local|/usr/bin|/opt|/etc|/var|/var/*|/home|/root|/boot|/srv)
        echo "error: refusing unsafe TRASHPANDA_PREFIX=$PREFIX" >&2
        exit 1
        ;;
esac

rm -f "$BIN_LINK" "$DESKTOP" "$ICON"
rm -rf -- "$PREFIX"

echo "Trashpanda removed."
echo "Receipts and settings in ~/.local/share/Trashpanda were left untouched."
