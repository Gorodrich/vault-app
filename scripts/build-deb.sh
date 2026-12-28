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

# アプリに入れる Java は JetBrains Runtime にする。標準の Java では、日本語の変換の候補がカーソルの位置に出ない（要件 4.61）。
# 版を上げるときは、番号と SHA-512 を https://github.com/JetBrains/JetBrainsRuntime/releases のものに直す。
jbr=jbrsdk-25.0.5.1-linux-x64-b635.117
jbrsum=fa55f740a8d15d25bcb6953cc4bab75803f9ddc22436981232b074ef54277f1e9619635328a62595e467cbf1ee00b95d23f93cf49f6ffb1b00c68f99a16ac14a
if [ ! -x "$work/$jbr/bin/jpackage" ]; then
  curl -fsSL "https://cache-redirector.jetbrains.com/intellij-jbr/$jbr.tar.gz" -o "$work/$jbr.tar.gz"
  echo "$jbrsum  $work/$jbr.tar.gz" | sha512sum -c --quiet
  rm -rf "$work/$jbr.part"
  mkdir -p "$work/$jbr.part"
  tar -xzf "$work/$jbr.tar.gz" -C "$work/$jbr.part" --strip-components=1
  mv "$work/$jbr.part" "$work/$jbr"   # 途中で止まったものを使わないように、できてから名前を付ける
  rm "$work/$jbr.tar.gz"
fi
export VAULT_PACKAGE_JDK="$work/$jbr"

mkdir -p "$work/src"
# 鍵や、この PC だけの設定は写さない
rsync -a --delete --exclude build/ --exclude .gradle/ --exclude .kotlin/ \
  --exclude local.properties --exclude google-services.json "$src/app" "$work/src/"
rsync -a --delete "$src/.git" "$work/src/"   # 版の番号（コミットの数）に使う
cd "$work/src/app"
rm -rf desktopApp/build/compose/binaries/main/deb   # 前の版の .deb を拾わないように
# 入れる Java を替えても、Gradle は前に作ったものを使い回すので、毎回作り直す
rm -rf desktopApp/build/compose/tmp/main/runtime desktopApp/build/compose/binaries/main/app
sed -i 's/\r$//' gradlew
sh ./gradlew -q :desktopApp:packageDeb

# jpackage は .deb にまとめるとき、アイコンを Java の標準のものに置き換えてしまう。StartupWMClass も書けない。
# どちらもアプリ一覧や Dock のアイコンに要るので、できた .deb を開いて直す（要件 4.58）。
fixed="$work/deb"
rm -rf "$fixed"
for deb in desktopApp/build/compose/binaries/main/deb/*.deb; do
  dpkg-deb -R "$deb" "$fixed"
  lib="$fixed/opt/vault-app/lib"
  want=$(grep '^JAVA_VERSION=' "$VAULT_PACKAGE_JDK/release")
  if ! grep -qxF "$want" "$lib/runtime/release"; then
    echo ".deb の中の Java が JetBrains Runtime（$want）でない" >&2
    exit 1
  fi
  entry="$lib/vault-app-Vault.desktop"
  # 名前が変わっていたら、直したつもりで配らないように止める
  if [ ! -f "$lib/Vault.png" ] || ! grep -qx 'Icon=/opt/vault-app/lib/Vault.png' "$entry"; then
    echo ".deb の中のアイコンか .desktop の場所が変わっている" >&2
    exit 1
  fi
  cp desktopApp/icon/vault.png "$lib/Vault.png"
  chmod 644 "$lib/Vault.png"
  sed -i '/^StartupWMClass=/d' "$entry"
  [ -z "$(tail -c1 "$entry")" ] || echo >> "$entry"
  echo 'StartupWMClass=ch-dri56-vault-desktop-MainKt' >> "$entry"   # Main.kt の nameWindowsAfterMain と同じ名前
  dpkg-deb --root-owner-group -b "$fixed" "$out/$(basename "$deb")" >/dev/null
  rm -rf "$fixed"
done
