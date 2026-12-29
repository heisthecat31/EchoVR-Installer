#!/bin/bash
# Builds out/EchoVR-Installer-V<version>.apk and signs it (.github/workflows/build.yml).
# INSTALLER_SIGNING: the text tools/copy-signing-secret.ps1 makes. CERTIFICATE: the SHA-256 the signer has to have.
set -euo pipefail
[ -n "${INSTALLER_SIGNING:-}" ] || { echo "::error::The repository secret INSTALLER_SIGNING is not set (run tools/copy-signing-secret.ps1)"; exit 1; }
keys=$(mktemp -d)
trap 'rm -rf "$keys"' EXIT
at=$(cygpath -m "$keys" 2>/dev/null || echo "$keys")   # as Gradle knows the folder, also in Git Bash
value() { printf '%s\n' "$INSTALLER_SIGNING" | tr -d '\r' | sed -n "s/^$1=//p"; }
for k in storePassword keyPassword; do
  v=$(value $k)
  [ -n "$v" ] || { echo "::error::INSTALLER_SIGNING has no $k: copy it again"; exit 1; }
  [ -z "${GITHUB_ACTIONS:-}" ] || echo "::add-mask::$v"
done
value storeBase64 | base64 -d > "$keys/installer.jks" || { echo "::error::INSTALLER_SIGNING is damaged: copy it again"; exit 1; }
{ echo "storeFile=$at/installer.jks"; for k in storePassword keyAlias keyPassword; do echo "$k=$(value $k)"; done; } > "$keys/keystore.properties"

rm -f local.properties   # names a folder of somebody's PC; ANDROID_HOME counts then
bash ./gradlew assembleRelease --console=plain "-PechovrSigningProps=$at/keystore.properties"

apk=app/build/outputs/apk/release/app-release.apk
version=$(sed -n 's/.*"versionName": *"\([^"]*\)".*/\1/p' app/build/outputs/apk/release/output-metadata.json)
[ -f "$apk" ] && [[ "$version" =~ ^[0-9]+(\.[0-9]+)+$ ]] || { echo "::error::no signed APK, or a strange version: '$version'"; exit 1; }
# Without this a wrong key would go unnoticed until nobody can update.
tools=$(ls -d "$ANDROID_HOME"/build-tools/*/ | sort -V | tail -1)
# How a signer's line starts depends on the build-tools ("Signer #1 certificate...", "V2 Signer: certificate..."): every one counts.
certs=$(java -jar "$tools/lib/apksigner.jar" verify --print-certs "$apk" | tr -d '\r')
got=$(sed -n 's/^.*Signer.* certificate SHA-256 digest: *//p' <<< "$certs" | sort -u)
[ -n "$got" ] || { echo "$certs"; echo "::error::can't read the signer from the apksigner of $tools (its output is above)"; exit 1; }
[ "$got" = "$CERTIFICATE" ] || { echo "::error::signed with another key ("$got"): players could not update"; exit 1; }

name="EchoVR-Installer-V$version"
mkdir -p out && cp "$apk" "out/$name.apk"
echo "$name.apk: $(stat -c %s "out/$name.apk") bytes, sha256 $(sha256sum "out/$name.apk" | cut -d' ' -f1), the usual key"
if [ -n "${GITHUB_ENV:-}" ]; then printf 'NAME=%s\nTAG=V%s\n' "$name" "$version" >> "$GITHUB_ENV"; fi
