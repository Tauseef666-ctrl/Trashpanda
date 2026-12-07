#!/usr/bin/env bash
# Install Trashpanda as a native Linux desktop app.
#
#   sudo ./packaging/linux/install.sh [path-to-app-image]
#
# The default source is the jpackage app-image produced by:
#   ./gradlew :app:createDistributable
#
# Nothing outside /opt/trashpanda, /usr/local/bin, /usr/share is written. The app's
# receipts and settings live in the invoking user's XDG data home, untouched here.
set -euo pipefail

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
APP_SRC="${1:-$REPO_DIR/app/build/compose/binaries/main/app/Trashpanda}"
PREFIX="${TRASHPANDA_PREFIX:-/opt/trashpanda}"
BIN_LINK="${TRASHPANDA_BIN:-/usr/local/bin/trashpanda}"
DESKTOP_DIR="${DESKTOP_DIR:-/usr/share/applications}"
ICON_DIR="${ICON_DIR:-/usr/share/icons/hicolor/1024x1024/apps}"

# Refuse prefixes whose replacement step would touch a system root.
case "$PREFIX" in
    /|/usr|/usr/local|/usr/bin|/opt|/etc|/var|/var/*|/home|/root|/boot|/srv)
        echo "error: refusing unsafe TRASHPANDA_PREFIX=$PREFIX" >&2
        exit 1
        ;;
esac
if [[ "$PREFIX" != /* || "$PREFIX" == *".."* ]]; then
    echo "error: TRASHPANDA_PREFIX must be an absolute path without '..'" >&2
    exit 1
fi

if [[ ! -x "$APP_SRC/bin/Trashpanda" ]]; then
    echo "error: no app image at $APP_SRC" >&2
    echo "build it first:  ./gradlew :app:createDistributable" >&2
    exit 1
fi

if [[ "$(id -u)" -ne 0 ]]; then
    echo "error: run with sudo (installs into $PREFIX and /usr/local/bin)" >&2
    exit 1
fi

echo "installing Trashpanda -> $PREFIX"
install -d "$PREFIX"
# Replace only this app's own directory contents; never recursive-delete the source.
find "$PREFIX" -mindepth 1 -maxdepth 1 -exec rm -rf -- {} +
cp -a "$APP_SRC/." "$PREFIX/"

# Compose's jlink runtime has no bin/java, and jpackage's native launcher aborts on
# exit on some libstdc++ builds. Add the matching JDK java binary so launch.sh can run
# the app directly with the bundled runtime.
RUNTIME_JAVA="$PREFIX/lib/runtime/bin/java"
if [[ ! -x "$RUNTIME_JAVA" ]]; then
    SRC_JAVA="${JAVA_HOME:+$JAVA_HOME/bin/java}"
    if [[ -z "$SRC_JAVA" || ! -x "$SRC_JAVA" ]]; then
        SRC_JAVA="$(command -v java || true)"
    fi
    if [[ -n "$SRC_JAVA" && -x "$SRC_JAVA" ]]; then
        install -Dm755 "$SRC_JAVA" "$RUNTIME_JAVA"
    else
        echo "warning: no JDK 21 java found; falling back to the jpackage launcher" >&2
    fi
fi
install -m 755 "$REPO_DIR/packaging/linux/launch.sh" "$PREFIX/launch.sh"

cat > "$BIN_LINK" <<EOF
#!/bin/sh
# Trashpanda launcher (installed $(date -u +%Y-%m-%d))
exec "$PREFIX/launch.sh" "\$@"
EOF
chmod 755 "$BIN_LINK"

install -d "$DESKTOP_DIR" "$ICON_DIR"
install -m 644 "$REPO_DIR/packaging/linux/trashpanda.desktop" "$DESKTOP_DIR/trashpanda.desktop"
if [[ -f "$REPO_DIR/docs/icon-1024.png" ]]; then
    install -m 644 "$REPO_DIR/docs/icon-1024.png" "$ICON_DIR/trashpanda.png"
fi

if command -v update-desktop-database >/dev/null 2>&1; then
    update-desktop-database "$DESKTOP_DIR" >/dev/null 2>&1 || true
fi
# ICON_DIR is <theme>/<size>/apps, so the theme root is two levels up. Only
# rebuild when that root really is an icon theme; a custom prefix must not turn
# this into a filesystem-wide scan.
ICON_THEME_DIR="$(dirname "$(dirname "$ICON_DIR")")"
if command -v gtk-update-icon-cache >/dev/null 2>&1 && [[ -f "$ICON_THEME_DIR/index.theme" ]]; then
    gtk-update-icon-cache -f -t "$ICON_THEME_DIR" >/dev/null 2>&1 || true
fi

echo "installed."
echo "  launch:      trashpanda"
echo "  app menu:    Trashpanda"
echo "  receipts:    ~/.local/share/Trashpanda/receipts"
echo "  uninstall:   sudo $REPO_DIR/packaging/linux/uninstall.sh"
