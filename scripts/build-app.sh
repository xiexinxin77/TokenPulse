#!/usr/bin/env bash
# Builds TokenPulse.app (Apple Silicon, macOS 13+) for personal use. Requires Xcode command line tools and
# a local JDK 17+. The app does not bundle a JRE: it runs the backend with the Java installed on this Mac.
#
#   scripts/build-app.sh             build into build/TokenPulse.app
#   scripts/build-app.sh --install   also quit the running copy, replace /Applications/TokenPulse.app, reopen
#
# Signing: set TP_SIGN_IDENTITY to the name of a self-signed "Code Signing" certificate in your keychain so
# the signature stays the same across rebuilds. Without it the app is signed ad hoc.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APP="$ROOT/build/TokenPulse.app"
INSTALL=false
[[ "${1:-}" == "--install" ]] && INSTALL=true

echo "==> Building backend jar"
(cd "$ROOT" && ./mvnw -q -B package -DskipTests)

echo "==> Building Swift shell"
swift build --package-path "$ROOT/macos" -c release --arch arm64
BIN_DIR="$(swift build --package-path "$ROOT/macos" -c release --arch arm64 --show-bin-path)"

echo "==> Assembling $APP"
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources/backend"
cp "$BIN_DIR/TokenPulse" "$APP/Contents/MacOS/TokenPulse"
cp "$ROOT/macos/Info.plist" "$APP/Contents/Info.plist"
cp "$ROOT/target/tokenpulse.jar" "$APP/Contents/Resources/backend/tokenpulse.jar"

echo "==> Signing (${TP_SIGN_IDENTITY:-ad hoc})"
codesign --force --sign "${TP_SIGN_IDENTITY:--}" "$APP"

if $INSTALL; then
    echo "==> Installing to /Applications"
    osascript -e 'tell application id "dev.tokenpulse.app" to quit' >/dev/null 2>&1 || true
    sleep 2
    rm -rf /Applications/TokenPulse.app
    cp -R "$APP" /Applications/TokenPulse.app
    open /Applications/TokenPulse.app
fi

echo "Done: $APP"
