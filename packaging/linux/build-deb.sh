#!/bin/sh
# Construit le paquet Debian de TVoilà.
# Usage : build-deb.sh VERSION ARCH(amd64|arm64) BINAIRE DOSSIER_SORTIE
set -eu
VER="$1"; ARCH="$2"; BIN="$3"; OUT="$4"
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(mktemp -d)"; chmod 755 "$ROOT"
install -Dm755 "$BIN" "$ROOT/usr/bin/tvoila"
install -Dm644 "$HERE/tvoila.desktop" "$ROOT/usr/share/applications/tvoila.desktop"
install -Dm644 "$HERE/icons/tvoila.svg" "$ROOT/usr/share/icons/hicolor/scalable/apps/tvoila.svg"
for s in 48 64 128 256 512; do
  install -Dm644 "$HERE/icons/tvoila-$s.png" "$ROOT/usr/share/icons/hicolor/${s}x${s}/apps/tvoila.png"
done
install -Dm644 "$HERE/copyright" "$ROOT/usr/share/doc/tvoila/copyright"
printf 'tvoila (%s) stable; urgency=low\n\n  * Version %s : voir https://github.com/N1c-0s (notes de version).\n\n -- N1c-0s <noreply@github.com>  %s\n' "$VER" "$VER" "$(date -R)" | gzip -9n > "$ROOT/usr/share/doc/tvoila/changelog.gz"
SIZE=$(du -sk "$ROOT/usr" | cut -f1)
mkdir -p "$ROOT/DEBIAN"
cat > "$ROOT/DEBIAN/control" <<CTL
Package: tvoila
Version: $VER
Architecture: $ARCH
Maintainer: N1c-0s <noreply@github.com>
Installed-Size: $SIZE
Section: video
Priority: optional
Homepage: https://github.com/N1c-0s
Recommends: chromium | google-chrome-stable | microsoft-edge-stable | brave-browser, ffmpeg, xdg-utils, xdg-user-dirs
Description: TVoilà - lecteur IPTV (Xtream Codes, M3U, portail MAC)
 Chaînes TV en direct avec guide des programmes, films et séries,
 favoris, reprise de lecture, enregistrements programmés et diffusion
 vers une TV. La fenêtre s'ouvre avec Chromium, Chrome ou Edge ;
 FFmpeg sert à lire les pistes audio que le navigateur ne décode pas.
 Créé par N1c-0s.
CTL
mkdir -p "$OUT"
dpkg-deb --root-owner-group -Zxz --build "$ROOT" "$OUT/TVoila-Linux-$ARCH.deb"
rm -rf "$ROOT"
