#!/usr/bin/env bash
# Fast local build & direct upload to the `iptv-latest` GitHub pre-release.
# Usage:
#   ./scripts/iptv-local-release.sh phone            # (~45s debug build, low RAM)
#   ./scripts/iptv-local-release.sh tv               # (~45s debug build, low RAM)
#   ./scripts/iptv-local-release.sh all              # (debug build both Phone & TV)
#   ./scripts/iptv-local-release.sh tv --release     # (R8-minified release APK; uses more RAM)
#
# Note: Pushing to `iptv` automatically triggers GitHub Actions to build full
# R8-minified + Baseline Profile Release APKs in parallel (~6-8 min, 0 VPS RAM).
#
# Auth (never stored in the repo):
#   Put a GitHub Fine-Grained PAT (Contents: Read & Write on Ronnie361/silo-android-iptv)
#   in ~/.config/silo-iptv/gh_token with `chmod 600 ~/.config/silo-iptv/gh_token`.

set -euo pipefail

TARGET="${1:-phone}"
MODE="${2:-debug}"
REPO="Ronnie361/silo-android-iptv"
TAG="iptv-latest"
TOKEN_FILE="${HOME}/.config/silo-iptv/gh_token"

if [ ! -s "${TOKEN_FILE}" ]; then
  echo "Missing GitHub token at ${TOKEN_FILE}" >&2
  echo "Create a Fine-Grained PAT (Contents: Read & Write on ${REPO}) and save it:" >&2
  echo "  mkdir -p ~/.config/silo-iptv && chmod 700 ~/.config/silo-iptv" >&2
  echo "  printf '%s' 'YOUR_TOKEN' > ~/.config/silo-iptv/gh_token && chmod 600 ~/.config/silo-iptv/gh_token" >&2
  exit 1
fi

TOKEN="$(tr -d '[:space:]' < "${TOKEN_FILE}")"
export JAVA_HOME="${JAVA_HOME:-$HOME/.local/jdk-21}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${REPO_ROOT}"

IS_RELEASE=0
if [ "${MODE}" = "--release" ] || [ "${MODE}" = "release" ]; then
  IS_RELEASE=1
fi

VARIANT="debug"
TASK_SUFFIX="Debug"
EXTRA_GRADLE_ARGS=()
JVM_XMX="1536m"
BUILD_LABEL="debug"

if [ "${IS_RELEASE}" -eq 1 ]; then
  VARIANT="release"
  TASK_SUFFIX="Release"
  KEYSTORE_FILE="${HOME}/.config/silo-iptv/silo-iptv-release.jks"
  KEYSTORE_PASS_FILE="${HOME}/.config/silo-iptv/keystore_password"
  if [ -s "${KEYSTORE_FILE}" ] && [ -s "${KEYSTORE_PASS_FILE}" ]; then
    export SILO_RELEASE_KEYSTORE="${KEYSTORE_FILE}"
    export SILO_RELEASE_KEYSTORE_PASSWORD="$(tr -d '[:space:]' < "${KEYSTORE_PASS_FILE}")"
    export SILO_RELEASE_KEY_ALIAS="silo-iptv"
  else
    EXTRA_GRADLE_ARGS+=("-PallowDebugReleaseSigning=true")
  fi
  JVM_XMX="2560m"
  BUILD_LABEL="minified Release (R8 + Baseline Profile)"
fi

TASKS=()
FILES=()

case "${TARGET}" in
  phone)
    TASKS+=(":androidApp:assemble${TASK_SUFFIX}")
    FILES+=(
      "androidApp/build/outputs/apk/${VARIANT}/androidApp-arm64-v8a-${VARIANT}.apk:silo-android-iptv-phone-arm64.apk"
      "androidApp/build/outputs/apk/${VARIANT}/androidApp-universal-${VARIANT}.apk:silo-android-iptv-phone-universal.apk"
    )
    ;;
  tv)
    TASKS+=(":androidTvApp:assemble${TASK_SUFFIX}")
    FILES+=(
      "androidTvApp/build/outputs/apk/${VARIANT}/androidTvApp-arm64-v8a-${VARIANT}.apk:silo-android-iptv-tv-arm64.apk"
      "androidTvApp/build/outputs/apk/${VARIANT}/androidTvApp-armeabi-v7a-${VARIANT}.apk:silo-android-iptv-tv-armeabi-v7a.apk"
      "androidTvApp/build/outputs/apk/${VARIANT}/androidTvApp-universal-${VARIANT}.apk:silo-android-iptv-tv-universal.apk"
    )
    ;;
  all)
    TASKS+=(":androidApp:assemble${TASK_SUFFIX}" ":androidTvApp:assemble${TASK_SUFFIX}")
    FILES+=(
      "androidApp/build/outputs/apk/${VARIANT}/androidApp-arm64-v8a-${VARIANT}.apk:silo-android-iptv-phone-arm64.apk"
      "androidApp/build/outputs/apk/${VARIANT}/androidApp-universal-${VARIANT}.apk:silo-android-iptv-phone-universal.apk"
      "androidTvApp/build/outputs/apk/${VARIANT}/androidTvApp-arm64-v8a-${VARIANT}.apk:silo-android-iptv-tv-arm64.apk"
      "androidTvApp/build/outputs/apk/${VARIANT}/androidTvApp-armeabi-v7a-${VARIANT}.apk:silo-android-iptv-tv-armeabi-v7a.apk"
      "androidTvApp/build/outputs/apk/${VARIANT}/androidTvApp-universal-${VARIANT}.apk:silo-android-iptv-tv-universal.apk"
    )
    ;;
  *)
    echo "Usage: $0 [phone|tv|all] [--release]" >&2
    exit 1
    ;;
esac

echo "==> Building ${TASKS[*]} (${BUILD_LABEL})..."
for task in "${TASKS[@]}"; do
  ./gradlew "${task}" "${EXTRA_GRADLE_ARGS[@]}" --no-daemon --max-workers=1 -Dorg.gradle.jvmargs="-Xmx${JVM_XMX} -Dfile.encoding=UTF-8"
done

SHORT_SHA="$(git rev-parse --short=9 HEAD)"
API="https://api.github.com/repos/${REPO}"

# Fetch or create the rolling `iptv-latest` release
RELEASE_JSON="$(curl -fsSL -H "Authorization: Bearer ${TOKEN}" -H "Accept: application/vnd.github+json" "${API}/releases/tags/${TAG}" || true)"
if [ -z "${RELEASE_JSON}" ]; then
  echo "==> Creating release ${TAG}..."
  RELEASE_JSON="$(curl -fsSL -X POST \
    -H "Authorization: Bearer ${TOKEN}" \
    -H "Accept: application/vnd.github+json" \
    "${API}/releases" \
    -d "{\"tag_name\":\"${TAG}\",\"target_commitish\":\"iptv\",\"name\":\"Silo Android IPTV (Latest)\",\"body\":\"Latest ${BUILD_LABEL} IPTV build (${SHORT_SHA}).\",\"prerelease\":true}")"
fi

RELEASE_ID="$(printf '%s' "${RELEASE_JSON}" | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')"

# Update release notes with latest commit SHA
curl -fsSL -X PATCH \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Accept: application/vnd.github+json" \
  "${API}/releases/${RELEASE_ID}" \
  -d "{\"name\":\"Silo Android IPTV (Latest)\",\"body\":\"Latest ${BUILD_LABEL} IPTV build from branch \`iptv\` (\`${SHORT_SHA}\`).\"}" >/dev/null

# Upload each APK (replacing any existing asset of the same name)
for entry in "${FILES[@]}"; do
  LOCAL_PATH="${entry%%:*}"
  ASSET_NAME="${entry##*:}"
  if [ ! -f "${LOCAL_PATH}" ]; then
    echo "Expected APK not found: ${LOCAL_PATH}" >&2
    exit 1
  fi

  EXISTING_ASSET_ID="$(printf '%s' "${RELEASE_JSON}" | python3 -c "import json,sys; assets=json.load(sys.stdin).get('assets',[]); print(next((a['id'] for a in assets if a['name']=='${ASSET_NAME}'), ''))")"
  if [ -n "${EXISTING_ASSET_ID}" ]; then
    echo "==> Replacing existing asset ${ASSET_NAME}..."
    curl -fsSL -X DELETE \
      -H "Authorization: Bearer ${TOKEN}" \
      -H "Accept: application/vnd.github+json" \
      "${API}/releases/assets/${EXISTING_ASSET_ID}" >/dev/null
  fi

  echo "==> Uploading ${ASSET_NAME}..."
  curl -fsSL -X POST \
    -H "Authorization: Bearer ${TOKEN}" \
    -H "Content-Type: application/vnd.android.package-archive" \
    --data-binary "@${LOCAL_PATH}" \
    "https://uploads.github.com/repos/${REPO}/releases/${RELEASE_ID}/assets?name=${ASSET_NAME}" >/dev/null
done

echo "==> Done! Download at: https://github.com/${REPO}/releases/tag/${TAG}"
