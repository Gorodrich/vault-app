#!/bin/sh
# Linux 版（.deb）を作る（要件 4.58）。jpackage は動かしている OS のものしか作れないので、Linux か WSL の中で動かす。
# 使い方: sh scripts/build-deb.sh <出力先のフォルダ>
# 前提: JDK 17 以上（JAVA_HOME か ~/.cache/vault-build/jdk）、git・rsync・fakeroot。Android SDK は要らない。
# Windows のフォルダの上で直接ビルドすると遅く、build/ も Windows のものと混ざるので、~/.cache/vault-build/src に写してから作る。
set -eu
out=$(cd "$1" && pwd)
src=$(cd "$(dirname "$0")/.." && pwd)
work="$HOME/.cache/vault-build"
if [ -z "${JAVA_HOME:-}" ]; then
  export JAVA_HOME="$work/jdk"
fi
if [ ! -x "$JAVA_HOME/bin/java" ]; then
  echo "JDK がない（JAVA_HOME か $work/jdk に置く）" >&2
  exit 1
fi
export GRADLE_USER_HOME="$work/gradle"
mkdir -p "$work/src"
# 鍵や、この PC だけの設定は写さない
rsync -a --delete --exclude build/ --exclude .gradle/ --exclude .kotlin/ \
  --exclude local.properties --exclude google-services.json "$src/app" "$work/src/"
rsync -a --delete "$src/.git" "$work/src/"   # 版の番号（コミットの数）に使う
cd "$work/src/app"
rm -rf desktopApp/build/compose/binaries/main/deb   # 前の版の .deb を拾わないように
sed -i 's/\r$//' gradlew
sh ./gradlew -q :desktopApp:packageDeb
cp desktopApp/build/compose/binaries/main/deb/*.deb "$out/"
