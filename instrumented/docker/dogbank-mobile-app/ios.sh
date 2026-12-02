#!/usr/bin/env bash
# =============================================================================
# DogBank Mobile no iOS (Capacitor) — simulador do Xcode no Mac
# =============================================================================
#   ./ios.sh check     confere Xcode, simulador e o gateway do DogBank
#   ./ios.sh build     build do app web + copia para o projeto iOS (cap sync)
#   ./ios.sh run       build + compila no Xcode + abre no simulador
#   ./ios.sh open      abre o projeto no Xcode (para rodar pelo botão ▶)
#
# Variáveis:
#   REACT_APP_API_BASE_URL  gateway que o app chama (padrão http://localhost;
#                           no simulador, localhost é o próprio Mac)
#   IOS_DEVICE              nome do simulador (padrão: o primeiro iPhone disponível)
#
# Sem Node no Mac, o build roda num container node:24 (Podman).
# =============================================================================
set -euo pipefail
cd "$(dirname "$0")"

API_URL="${REACT_APP_API_BASE_URL:-http://localhost}"
BUNDLE_ID="com.dogbank.mobile"
PROJECT="ios/App/App.xcodeproj"
DERIVED="ios/DerivedData"
APP_PATH="$DERIVED/Build/Products/Debug-iphonesimulator/App.app"

info() { printf '\033[0;34m==>\033[0m %s\n' "$*"; }
ok()   { printf '\033[0;32m ✓\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m ⚠\033[0m  %s\n' "$*"; }
die()  { printf '\033[0;31m ✗ %s\033[0m\n' "$*" >&2; exit 1; }

node_run() {  # roda um comando npm/npx no Mac ou, sem Node, num container
  if command -v node >/dev/null 2>&1 && [ "$(node -p 'process.versions.node.split(".")[0]')" -ge 24 ]; then
    REACT_APP_API_BASE_URL="$API_URL" CI=false sh -c "$1"
  else
    command -v podman >/dev/null 2>&1 || die "Precisa de Node 24+ (brew install node) ou do Podman."
    podman run --rm -v "$PWD:/app" -w /app -e CI=false -e REACT_APP_API_BASE_URL="$API_URL" \
      docker.io/library/node:24-bookworm-slim sh -c "$1"
  fi
}

xcode_ok() {
  xcodebuild -version >/dev/null 2>&1 && xcrun --sdk iphonesimulator --show-sdk-path >/dev/null 2>&1
}

pick_device() {  # imprime o UDID do simulador escolhido
  local name="${IOS_DEVICE:-}"
  xcrun simctl list devices available -j | /usr/bin/python3 -I -c '
import json, sys
want = sys.argv[1]
devs = [d for rt, ds in json.load(sys.stdin)["devices"].items() if "iOS" in rt for d in ds]
iphones = [d for d in devs if d["name"].startswith("iPhone")]
pick = [d for d in devs if d["name"] == want] if want else iphones[-1:]
print(pick[0]["udid"] if pick else "")
' "$name"
}

create_device() {  # runtime do iOS instalado mas sem iPhone criado: cria um "DogBank iPhone"
  local runtime devtype
  runtime="$(xcrun simctl list runtimes available -j | /usr/bin/python3 -I -c '
import json, sys
rts = [r for r in json.load(sys.stdin)["runtimes"] if r["platform"] == "iOS"]
print(rts[-1]["identifier"] if rts else "")')"
  [ -n "$runtime" ] || return 0
  devtype="$(xcrun simctl list devicetypes -j | /usr/bin/python3 -I -c '
import json, sys
ts = [t for t in json.load(sys.stdin)["devicetypes"] if t["name"].startswith("iPhone") and "Pro" in t["name"]]
print(ts[-1]["identifier"] if ts else "")')"
  [ -n "$devtype" ] || return 0
  xcrun simctl create "DogBank iPhone" "$devtype" "$runtime"
}

cmd_check() {
  info "Xcode"
  if xcode_ok; then
    ok "$(xcodebuild -version | head -1) ($(xcode-select -p))"
  else
    warn "Xcode não está pronto. Depois que terminar de baixar:"
    echo "     sudo xcode-select -s /Applications/Xcode.app"
    echo "     sudo xcodebuild -license accept"
    echo "     xcodebuild -runFirstLaunch"
    echo "     xcodebuild -downloadPlatform iOS     # simulador do iOS, se não veio junto"
    return 1
  fi
  info "Simulador"
  local udid; udid="$(pick_device)"
  if [ -n "$udid" ]; then ok "Simulador: $udid"
  elif xcrun simctl list runtimes available | grep -q '^iOS'; then ok "Runtime do iOS instalado (o run cria o simulador)"
  else warn "Runtime do simulador do iOS ainda não instalado: xcodebuild -downloadPlatform iOS"; return 1; fi
  info "Gateway do DogBank ($API_URL)"
  if curl -sf -m 5 -o /dev/null "$API_URL/health"; then ok "Gateway respondendo"; else warn "Gateway fora do ar: suba a stack (../dogbank/subir-podman.sh)"; fi
}

cmd_build() {
  info "Build do app web com API em $API_URL e sync para o iOS"
  node_run '[ -d node_modules/@capacitor/ios ] || npm install --no-audit --no-fund; npm run build && npx cap sync ios'
  ok "Projeto iOS atualizado em ios/App"
}

cmd_run() {
  xcode_ok || { cmd_check; exit 1; }
  cmd_build
  local udid; udid="$(pick_device)"
  [ -n "$udid" ] || udid="$(create_device)"
  [ -n "$udid" ] || die "Nenhum simulador de iPhone disponível (xcodebuild -downloadPlatform iOS)."
  info "Compilando para o simulador $udid"
  xcodebuild -project "$PROJECT" -scheme App -configuration Debug -sdk iphonesimulator \
    -destination "id=$udid" -derivedDataPath "$DERIVED" build -quiet
  info "Abrindo no simulador"
  xcrun simctl boot "$udid" 2>/dev/null || true
  # Xcode 27 mostra os simuladores no DeviceHub; versões anteriores, no Simulator
  open -a DeviceHub 2>/dev/null || open -a Simulator 2>/dev/null || true
  xcrun simctl install "$udid" "$APP_PATH"
  xcrun simctl launch "$udid" "$BUNDLE_ID"
  ok "DogBank rodando no simulador (CPF 12345678915 / senha 123456)"
}

case "${1:-check}" in
  check) cmd_check ;;
  build) cmd_build ;;
  run)   cmd_run ;;
  open)  open "$PROJECT" ;;
  *) echo "uso: $0 [check|build|run|open]"; exit 1 ;;
esac
