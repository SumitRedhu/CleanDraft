#!/usr/bin/env bash
set -euo pipefail

SDK_VERSION="${1:-16-robolectric-13921718-i7}"
GROUP_PATH="org/robolectric"
ARTIFACT_ID="android-all-instrumented"
REL_DIR="${GROUP_PATH}/${ARTIFACT_ID}/${SDK_VERSION}"
M2_REPO="${MAVEN_REPO_LOCAL:-${HOME}/.m2/repository}"
TARGET_DIR="${M2_REPO}/${REL_DIR}"
JAR_NAME="${ARTIFACT_ID}-${SDK_VERSION}.jar"
POM_NAME="${ARTIFACT_ID}-${SDK_VERSION}.pom"
JAR_PATH="${TARGET_DIR}/${JAR_NAME}"
POM_PATH="${TARGET_DIR}/${POM_NAME}"

is_valid_jar() {
  local file="$1"
  [ -s "$file" ] && unzip -tq "$file" >/dev/null 2>&1
}

if is_valid_jar "$JAR_PATH"; then
  echo "Robolectric SDK already cached at ${JAR_PATH}"
  exit 0
fi

mkdir -p "$TARGET_DIR"
rm -f "${JAR_PATH}.tmp" "${JAR_PATH}.sha1"

REPOS=(
  "https://maven-central.storage-download.googleapis.com/maven2"
  "https://repo1.maven.org/maven2"
  "https://repo.maven.apache.org/maven2"
)

for BASE_URL in "${REPOS[@]}"; do
  echo "Attempting to fetch ${JAR_NAME} from ${BASE_URL}..."
  if curl -fSL --retry 5 --retry-delay 5 --retry-all-errors --connect-timeout 20 \
    "${BASE_URL}/${REL_DIR}/${JAR_NAME}" -o "${JAR_PATH}.tmp"; then
    if curl -fsSL --retry 3 --connect-timeout 15 \
      "${BASE_URL}/${REL_DIR}/${JAR_NAME}.sha1" -o "${JAR_PATH}.sha1"; then
      EXPECTED_SHA1="$(grep -oE '[0-9a-fA-F]{40}' "${JAR_PATH}.sha1" | head -n1 | tr 'A-F' 'a-f' || true)"
      ACTUAL_SHA1="$(sha1sum "${JAR_PATH}.tmp" | awk '{print $1}')"
      if [ -n "$EXPECTED_SHA1" ] && [ "$EXPECTED_SHA1" != "$ACTUAL_SHA1" ]; then
        echo "::warning::SHA1 mismatch from ${BASE_URL} (${ACTUAL_SHA1} != ${EXPECTED_SHA1})"
        rm -f "${JAR_PATH}.tmp" "${JAR_PATH}.sha1"
        continue
      fi
    fi

    if is_valid_jar "${JAR_PATH}.tmp"; then
      mv "${JAR_PATH}.tmp" "$JAR_PATH"
      rm -f "${JAR_PATH}.sha1"
      curl -fsSL --retry 3 --connect-timeout 15 \
        "${BASE_URL}/${REL_DIR}/${POM_NAME}" -o "$POM_PATH" || true
      echo "Successfully cached ${JAR_PATH}"
      exit 0
    else
      echo "::warning::Downloaded file from ${BASE_URL} failed zip integrity check"
      rm -f "${JAR_PATH}.tmp" "${JAR_PATH}.sha1"
    fi
  else
    echo "::warning::Failed to download ${JAR_NAME} from ${BASE_URL}"
    rm -f "${JAR_PATH}.tmp" "${JAR_PATH}.sha1"
  fi
done

echo "::error::Unable to fetch Robolectric SDK artifact ${GROUP_PATH}:${ARTIFACT_ID}:${SDK_VERSION} from any mirror."
exit 1
