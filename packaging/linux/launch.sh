#!/bin/sh
# Launch Trashpanda from its app image without the jpackage launcher.
#
# The jpackage launcher's C++ logger aborts on exit on some glibc/libstdc++ versions
# ("pure virtual method called"). Running the bundled JVM directly is the same app,
# with a clean exit and no core dump. The wrapper still works if the platform's normal
# launcher is preferred: set TRASHPANDA_USE_JPACKAGE_LAUNCHER=1.
set -eu

APP_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)

if [ "${TRASHPANDA_USE_JPACKAGE_LAUNCHER:-0}" = "1" ] && [ -x "$APP_DIR/bin/Trashpanda" ]; then
    exec "$APP_DIR/bin/Trashpanda" "$@"
fi

JAVA="$APP_DIR/lib/runtime/bin/java"
[ -x "$JAVA" ] || JAVA=$(command -v java || true)
if [ -z "${JAVA:-}" ] || [ ! -x "$JAVA" ]; then
    echo "Trashpanda: no Java runtime found. Reinstall with a JDK 21 or use TRASHPANDA_USE_JPACKAGE_LAUNCHER=1." >&2
    exit 1
fi

exec "$JAVA" \
    -Djpackage.app-version=0.3.0 \
    -Dcompose.application.resources.dir="$APP_DIR/lib/app/resources" \
    -Dcompose.application.configure.swing.globals=true \
    -Dskiko.library.path="$APP_DIR/lib/app" \
    -cp "$APP_DIR/lib/app/*" \
    trashpanda.app.MainKt "$@"
