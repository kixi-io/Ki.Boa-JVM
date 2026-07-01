#!/usr/bin/env bash
# install.sh — install Boa into ~/.ki/boa and expose `boa` / `boar` on PATH.
#
# This script is bundled at the root of the distribution archive produced by
# `./gradlew kiDist`. Run it from inside the unpacked archive:
#
#     tar xzf boa.tar.gz && cd boa && ./install.sh
#
# It mirrors the layout other Ki tools use so everything lives under ~/.ki.

set -euo pipefail

KI_HOME="${KI_HOME:-$HOME/.ki}"
DEST="$KI_HOME/boa"
SRC_DIR="$(cd -P "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

echo "Installing Boa into $DEST ..."
mkdir -p "$DEST"
cp -R "$SRC_DIR/bin" "$DEST/"
cp -R "$SRC_DIR/lib" "$DEST/"
[ -f "$SRC_DIR/VERSION" ] && cp "$SRC_DIR/VERSION" "$DEST/"

chmod +x "$DEST/bin/boa" "$DEST/bin/boar" 2>/dev/null || true

# Expose launchers on PATH via ~/.ki/bin (a single dir users add to PATH once).
LINK_DIR="$KI_HOME/bin"
mkdir -p "$LINK_DIR"
ln -sf "$DEST/bin/boa"  "$LINK_DIR/boa"
ln -sf "$DEST/bin/boar" "$LINK_DIR/boar"

VERSION="$(cat "$DEST/VERSION" 2>/dev/null || echo dev)"
echo "Boa $VERSION installed."
echo

case ":$PATH:" in
    *":$LINK_DIR:"*)
        echo "Ready. Try:  boar"
        ;;
    *)
        echo "Add this to your shell profile (~/.bashrc, ~/.zshrc) to finish:"
        echo
        echo "    export PATH=\"$LINK_DIR:\$PATH\""
        echo
        echo "Then restart your shell and run:  boar"
        ;;
esac
