#!/bin/bash
# Собирает готовую программу для Linux x64. Перед этим: gradlew :desktop:linuxJars
# [VERSION=1.2.3] package-linux.sh [папка JDK 21]
set -e
root=$(dirname "$(dirname "$(readlink -f "$0")")"); jdk=${1:-$JAVA_HOME}; w=$(mktemp -d); trap 'rm -rf "$w"' EXIT
mkdir -p "$w/res"; cp "$root"/desktop/bundle/linux/* "$w/res/" 2>/dev/null || true
"$jdk/bin/jpackage" --type app-image --name rkflash --app-version "${VERSION:-1.0.0}" --vendor RKFlash --input "$root/desktop/build/linux/jars" --main-jar desktop.jar \
  --main-class ru.rkflash.desktop.MainKt --icon "$root/desktop/icons/rkflash.png" --add-modules java.desktop,java.logging,jdk.unsupported,jdk.localedata,java.prefs \
  --jlink-options "--strip-debug --no-header-files --no-man-pages --include-locales=ru,en" --java-options -Xmx512m --java-options '-Drkflash.resources=$APPDIR' --dest "$w"
cp "$root/LICENSE" "$w/rkflash/"; mkdir -p "$root/dist"; tar czf "$root/dist/RKFlash-linux-x64.tar.gz" -C "$w" rkflash
ls -l "$root/dist/RKFlash-linux-x64.tar.gz"
