#!/bin/sh
# アプリのリリース（要件 4.30・4.58）: Android の APK、Windows の MSI、Linux の .deb を作り、GitHub Releases に v0.1.N として上げる。
# アプリがこのリポジトリの最新のリリースを見て、アプリの中から更新する（要件 4.59）。拡張子で選ぶので、端末ごとに1つだけ置く。
# 使い方（リポジトリの一番上で）: sh scripts/release-app.sh
# 前提: 署名の鍵が ~/.vault-app-signing/（VAULT_SIGNING_DIR で変えられる）、gh にログイン済み。
# .deb は WSL の中で作る（scripts/build-deb.sh）。WSL が使えないときは SKIP_DEB=1 で飛ばす。
set -eu
cd "$(dirname "$0")/.."

# 入っていない変更があると、APK とコミットが食い違うので止める
if [ -n "$(git status --porcelain -- app)" ]; then
  echo "app/ にコミットしていない変更がある。先にコミットする" >&2
  exit 1
fi
# Firebase の設定（リポジトリに入れない）がないと、プッシュ通知の使えない版ができるので止める
if [ ! -f app/androidApp/google-services.json ]; then
  echo "app/androidApp/google-services.json がない（Firebase のコンソールから取る）" >&2
  exit 1
fi
git fetch -q origin
if [ "$(git rev-parse HEAD)" != "$(git rev-parse @{u})" ]; then
  echo "push していないコミットがある（または origin が先に進んでいる）。先にそろえる" >&2
  exit 1
fi

n=$(git rev-list --count HEAD)
ver="0.1.$n"
tag="v$ver"
if gh release view "$tag" >/dev/null 2>&1; then
  echo "$tag はもう上げてある（新しいコミットがないと版が上がらない）" >&2
  exit 1
fi

(cd app && ./gradlew.bat -q :androidApp:assembleRelease :desktopApp:packageMsi)
apk="app/androidApp/build/outputs/apk/release/androidApp-release.apk"
out="app/androidApp/build/outputs/apk/release/vault-$ver.apk"
cp "$apk" "$out"
set -- "$out" "app/desktopApp/build/compose/binaries/main/msi/Vault-$ver.msi"
if [ -z "${SKIP_DEB:-}" ]; then
  deb="app/desktopApp/build/deb"
  rm -rf "$deb"
  mkdir -p "$deb"
  # Git Bash に /mnt/c/… を書き換えさせない
  MSYS_NO_PATHCONV=1 wsl.exe -- sh scripts/build-deb.sh app/desktopApp/build/deb </dev/null
  set -- "$@" "$deb"/*.deb
fi

# 前のリリースからのコミットの題を、リリースの説明にする
prev=$(git describe --tags --abbrev=0 --match 'v0.1.*' 2>/dev/null || true)
if [ -n "$prev" ]; then
  notes=$(git log --format='- %s' "$prev..HEAD" -- app)
else
  notes="最初のリリース"
fi
[ -n "$notes" ] || notes="（app/ の変更なし）"

gh release create "$tag" "$@" --title "$ver" --notes "$notes" --target "$(git rev-parse HEAD)"
echo "上げた: $tag"
