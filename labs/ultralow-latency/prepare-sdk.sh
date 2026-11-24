#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if [[ -f .env ]]; then set -a; source .env; set +a; fi
version=${DD_JAVA_AGENT_VERSION:-1.57.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo 'Use a fixed SDK release x.y.z' >&2; exit 1; }
mkdir -p artifacts
url="https://repo.maven.apache.org/maven2/com/datadoghq/dd-java-agent/$version/dd-java-agent-$version.jar"
curl -fsSL --retry 2 "$url" -o artifacts/dd-java-agent.jar.tmp
expected=$(curl -fsSL --retry 2 "$url.sha256")
if command -v sha256sum >/dev/null; then
  actual=$(sha256sum artifacts/dd-java-agent.jar.tmp | awk '{print $1}')
else
  actual=$(shasum -a 256 artifacts/dd-java-agent.jar.tmp | awk '{print $1}')
fi
[[ "$actual" == "$expected" ]] || { echo 'SDK checksum mismatch' >&2; exit 1; }
mv artifacts/dd-java-agent.jar.tmp artifacts/dd-java-agent.jar
printf '%s  dd-java-agent.jar\n' "$actual" > artifacts/dd-java-agent.sha256
printf '%s\n' "$version" > artifacts/dd-java-agent.version
echo "SDK $version verified: $actual"
