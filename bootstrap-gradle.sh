#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
version=8.13
dir="$PWD/.gradle-bootstrap"
url="https://services.gradle.org/distributions/gradle-$version-bin.zip"
mkdir -p "$dir"
if [[ ! -x "$dir/gradle-$version/bin/gradle" ]]; then
  curl -fL --proto '=https' "$url" -o "$dir/gradle.zip"
  expected="$(curl -fL --proto '=https' "$url.sha256" | tr -d '[:space:]')"
  actual="$(sha256sum "$dir/gradle.zip" | cut -d' ' -f1)"
  [[ "$actual" == "$expected" ]] || { echo 'Gradle SHA-256 verification failed'; exit 1; }
  unzip -oq "$dir/gradle.zip" -d "$dir"
fi
"$dir/gradle-$version/bin/gradle" wrapper --gradle-version "$version"
