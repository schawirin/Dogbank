#!/usr/bin/env bash
# =============================================================================
# DogBank - Subir no Podman (macOS)
# =============================================================================
# Uso:
#   ./subir-podman.sh            # prepara tudo e sobe a stack
#   ./subir-podman.sh status     # lista containers e saude
#   ./subir-podman.sh token      # copia o token do EvilDog para a area de transferencia
#   ./subir-podman.sh fix        # inicia containers parados e reinicia o nginx (apos recriar algo)
#   ./subir-podman.sh logs [svc] # segue logs (todos ou de um servico)
#   ./subir-podman.sh down       # para e remove containers (mantem dados)
#   ./subir-podman.sh clean      # para e remove containers E volumes
#
# Variaveis opcionais (so usadas ao CRIAR/REDIMENSIONAR a maquina Podman):
#   DOGBANK_VM_MEMORY (MiB)  DOGBANK_VM_CPUS  DOGBANK_VM_DISK (GB)
#
# Compativel com o bash 3.2 que vem no macOS.
# =============================================================================
set -euo pipefail
cd "$(dirname "$0")"

COMPOSE_FILES=(-f docker-compose.full.yml -f docker-compose.podman.yml)
ENV_FILE=".env"
HEALTH_URL="http://localhost/health"
MIN_MEMORY_MB=10240
MAX_CLOCK_DRIFT_SECONDS=5

C_RED=$'\033[0;31m'; C_GRN=$'\033[0;32m'; C_YLW=$'\033[1;33m'
C_BLU=$'\033[0;34m'; C_CYN=$'\033[0;36m'; C_OFF=$'\033[0m'

info() { printf '%s==>%s %s\n' "$C_BLU" "$C_OFF" "$*"; }
ok()   { printf '%s ✓%s %s\n' "$C_GRN" "$C_OFF" "$*"; }
warn() { printf '%s ⚠%s  %s\n' "$C_YLW" "$C_OFF" "$*"; }
die()  { printf '%s ✗ %s%s\n' "$C_RED" "$*" "$C_OFF" >&2; exit 1; }

ask_yes() {  # pergunta com default "sim"
  local ans=""
  read -r -p "$1 [S/n] " ans || true
  case "$ans" in ""|[SsYy]*) return 0 ;; *) return 1 ;; esac
}

# Prefere o docker-compose v2 (respeita depends_on/health); cai no podman-compose se nao houver.
compose() {
  if command -v docker-compose >/dev/null 2>&1; then
    local sock
    sock="$(podman machine inspect "${MACHINE:-$(podman machine list --format '{{.Name}}' | head -1 | tr -d '*')}" --format '{{.ConnectionInfo.PodmanSocket.Path}}' 2>/dev/null)"
    COMPOSE_PARALLEL_LIMIT=1 DOCKER_HOST="unix://${sock}" docker-compose "${COMPOSE_FILES[@]}" "$@"
  else
    podman-compose "${COMPOSE_FILES[@]}" "$@"
  fi
}

# ---------------------------------------------------------------------------
# .env helpers (sem sed -i, que e diferente no macOS)
# ---------------------------------------------------------------------------
get_env() {
  [ -f "$ENV_FILE" ] || return 0
  awk -F= -v key="$1" '$1 == key { sub(/^[^=]*=/, ""); print; exit }' "$ENV_FILE"
}

set_env() {
  local key="$1" value="$2" tmp
  tmp="$(mktemp "${ENV_FILE}.tmp.XXXXXX")"
  awk -v key="$key" -v value="$value" '
    BEGIN { found = 0 }
    $0 ~ ("^" key "=") { if (!found) print key "=" value; found = 1; next }
    { print }
    END { if (!found) print key "=" value }
  ' "$ENV_FILE" > "$tmp"
  chmod 600 "$tmp"
  mv "$tmp" "$ENV_FILE"
}

is_placeholder() {
  case "${1:-}" in ""|sua-*|seu-*|dummy*|defina-*|YOUR_*) return 0 ;; *) return 1 ;; esac
}

# ---------------------------------------------------------------------------
# 1. Ferramentas
# ---------------------------------------------------------------------------
ensure_tool() {  # $1 comando, $2 formula brew
  if command -v "$1" >/dev/null 2>&1; then ok "$1 encontrado"; return; fi
  if command -v brew >/dev/null 2>&1 && ask_yes "$1 nao encontrado. Instalar com 'brew install $2'?"; then
    brew install "$2"
  else
    die "$1 e necessario. Instale com: brew install $2"
  fi
}

check_tools() {
  info "Verificando ferramentas"
  [ "$(uname -s)" = "Darwin" ] || warn "Este script foi pensado para macOS; seguindo mesmo assim."
  ensure_tool podman podman
  ensure_tool podman-compose podman-compose
  command -v openssl >/dev/null 2>&1 || die "openssl nao encontrado"
  command -v curl    >/dev/null 2>&1 || die "curl nao encontrado"
}

# ---------------------------------------------------------------------------
# 2. Maquina Podman
# ---------------------------------------------------------------------------
MACHINE=""

recommended_memory() {
  local total_gb
  total_gb=$(( $(sysctl -n hw.memsize 2>/dev/null || echo 17179869184) / 1073741824 ))
  if   [ "$total_gb" -ge 32 ]; then echo 14336
  elif [ "$total_gb" -ge 24 ]; then echo 12288
  elif [ "$total_gb" -ge 16 ]; then echo 10240
  else
    warn "Seu Mac tem ${total_gb}GB de RAM; a stack completa e pesada e pode ficar lenta." >&2
    echo 8192
  fi
}

recommended_cpus() {
  local n
  n=$(sysctl -n hw.ncpu 2>/dev/null || echo 4)
  n=$(( n - 2 )); [ "$n" -lt 2 ] && n=2; [ "$n" -gt 6 ] && n=6
  echo "$n"
}

machine_field() { podman machine inspect "$MACHINE" --format "$1" 2>/dev/null | tr -d '\r' || true; }
vm_ssh() { podman machine ssh "$MACHINE" "$@" 2>/dev/null | tr -d '\r' || true; }

setup_machine() {
  info "Configurando a maquina Podman"
  local want_mem want_cpus want_disk
  want_mem="${DOGBANK_VM_MEMORY:-$(recommended_memory)}"
  want_cpus="${DOGBANK_VM_CPUS:-$(recommended_cpus)}"
  want_disk="${DOGBANK_VM_DISK:-100}"

  MACHINE="$(podman machine list --format '{{.Name}}|{{.Default}}' 2>/dev/null \
             | awk -F'|' '$2 == "true" { sub(/\*$/, "", $1); print $1; exit }')"
  [ -z "$MACHINE" ] && MACHINE="$(podman machine list --format '{{.Name}}' 2>/dev/null | head -1 | sed 's/\*$//')"

  if [ -z "$MACHINE" ]; then
    info "Nenhuma maquina encontrada. Criando: ${want_cpus} CPUs, ${want_mem} MiB RAM, ${want_disk} GB disco, rootful"
    podman machine init --cpus "$want_cpus" --memory "$want_mem" --disk-size "$want_disk" --rootful
    MACHINE="podman-machine-default"
  else
    ok "Maquina existente: $MACHINE"
    local rootful mem state changes=""
    rootful="$(machine_field '{{.Rootful}}')"
    mem="$(machine_field '{{.Resources.Memory}}')"
    state="$(machine_field '{{.State}}')"

    if [ "$rootful" != "true" ]; then
      warn "A maquina esta em modo rootless. O datadog-agent precisa do socket do Podman como root"
      warn "para coletar logs e metricas dos containers (rootless tambem sobe, mas a coleta fica parcial)."
      if ask_yes "Mudar a maquina para rootful? (imagens/containers rootless existentes ficam invisiveis ate voltar)"; then
        changes="$changes --rootful"
      fi
    fi
    if [ -n "$mem" ] && [ "$mem" -lt "$MIN_MEMORY_MB" ] 2>/dev/null; then
      warn "A maquina tem ${mem} MiB de RAM; recomendado >= ${MIN_MEMORY_MB} MiB para ~20 containers."
      if ask_yes "Aumentar para ${want_mem} MiB e ${want_cpus} CPUs?"; then
        changes="$changes --memory $want_mem --cpus $want_cpus"
      fi
    fi
    if [ -n "$changes" ]; then
      if [ "$state" = "running" ]; then
        info "Parando a maquina para aplicar:$changes"
        podman machine stop "$MACHINE"
      fi
      # shellcheck disable=SC2086
      podman machine set $changes "$MACHINE"
    fi
  fi

  if [ "$(machine_field '{{.State}}')" != "running" ]; then
    info "Iniciando a maquina $MACHINE"
    podman machine start "$MACHINE" || die "Falha ao iniciar. Se outra maquina estiver rodando, pare com 'podman machine stop <nome>'."
  fi
  podman info >/dev/null 2>&1 || die "O Podman nao respondeu apos iniciar a maquina."
  ok "Maquina $MACHINE rodando"

  # Socket que o evildog-api usa para criar containers efemeros
  local sock
  if [ "$(machine_field '{{.Rootful}}')" = "true" ]; then
    sock="/run/podman/podman.sock"
    # O datadog-agent monta /var/run/docker.sock; garante o link no VM
    # (string unica: o podman machine ssh junta os argumentos e perderia as aspas)
    vm_ssh "sudo sh -c 'test -S /run/docker.sock || ln -sf /run/podman/podman.sock /run/docker.sock'" >/dev/null || true
  else
    local uid; uid="$(vm_ssh id -u | tail -1)"
    sock="/run/user/${uid:-1000}/podman/podman.sock"
  fi
  PODMAN_SOCK_VALUE="$sock"
  ok "Socket do Podman no VM: $sock"
}

sync_clock() {
  local host vm drift
  host="$(date -u +%s)"
  vm="$(vm_ssh date -u +%s | tail -1)"
  case "$vm" in ''|*[!0-9]*) return 0 ;; esac
  drift=$(( host - vm )); [ "$drift" -lt 0 ] && drift=$(( -drift ))
  if [ "$drift" -gt "$MAX_CLOCK_DRIFT_SECONDS" ]; then
    info "Relogio do VM ${drift}s fora de sincronia (comum apos o Mac dormir). Corrigindo..."
    vm_ssh sudo date -u -s "@$(date -u +%s)" >/dev/null || warn "Nao consegui ajustar o relogio do VM"
  fi
  ok "Relogio do VM sincronizado"
}

# ---------------------------------------------------------------------------
# 3. .env e segredos
# ---------------------------------------------------------------------------
setup_env() {
  info "Configurando $ENV_FILE"
  if [ ! -f "$ENV_FILE" ]; then
    cp .env.example "$ENV_FILE"; chmod 600 "$ENV_FILE"
    ok "$ENV_FILE criado a partir de .env.example"
  fi

  local v site
  v="$(get_env DD_API_KEY)"
  if is_placeholder "$v"; then
    printf '%sDD_API_KEY%s (Datadog > Organization Settings > API Keys; nao aparece na tela): ' "$C_YLW" "$C_OFF"
    read -rs v; echo
    is_placeholder "$v" && die "DD_API_KEY e obrigatoria: sem ela o datadog-agent nao sobe e chatbot/load-generator dependem dele."
    set_env DD_API_KEY "$v"
  fi
  site="$(get_env DD_SITE)"; site="${site:-datadoghq.com}"
  if curl -s -m 10 -H "DD-API-KEY: $v" "https://api.${site}/api/v1/validate" | grep -q '"valid":true'; then
    ok "DD_API_KEY valida em $site"
  else
    warn "Nao consegui validar a DD_API_KEY em $site (confira a chave e o DD_SITE no $ENV_FILE)."
  fi

  v="$(get_env GROQ_API_KEY)"
  # "dummy-key-chatbot-disabled" = usuario ja escolheu pular; nao pergunta de novo
  if is_placeholder "$v" && [ "$v" != "dummy-key-chatbot-disabled" ]; then
    printf '%sGROQ_API_KEY%s (console.groq.com, comeca com gsk_; ENTER para pular -> chatbot em modo mock): ' "$C_YLW" "$C_OFF"
    read -rs v; echo
    if [ -z "$v" ]; then v="dummy-key-chatbot-disabled"; warn "Sem Groq: o DogBot usara respostas pre-definidas."; fi
    set_env GROQ_API_KEY "$v"
  fi
  set_env OPENAI_API_KEY "$(get_env GROQ_API_KEY)"

  # DD_APP_KEY so e usada pelo private-action-runner (desligado por padrao)
  is_placeholder "$(get_env DD_APP_KEY)" && set_env DD_APP_KEY ""

  set_env PODMAN_SOCK "$PODMAN_SOCK_VALUE"

  # Tokens obrigatorios do EvilDog (o compose falha sem eles)
  bash ./setup-demo-secrets.sh
  ok "$ENV_FILE pronto"
}

# ---------------------------------------------------------------------------
# 4. Arquivos que estao no .gitignore e o compose monta
# ---------------------------------------------------------------------------
setup_files() {
  info "Preparando certificados e pastas locais"
  mkdir -p nginx/certs datadog/private-action-runner/config
  local crt="nginx/certs/lab.dogbank.dog.pem" key="nginx/certs/lab.dogbank.dog-key.pem"
  if [ -f "$crt" ] && [ -f "$key" ]; then
    ok "Certificado HTTPS ja existe"
  elif command -v mkcert >/dev/null 2>&1; then
    mkcert -cert-file "$crt" -key-file "$key" lab.dogbank.dog localhost 127.0.0.1
    ok "Certificado gerado com mkcert (confiavel no navegador)"
  else
    local cnf; cnf="$(mktemp)"
    cat > "$cnf" <<'EOF'
[req]
distinguished_name = dn
x509_extensions = v3_req
prompt = no
[dn]
CN = lab.dogbank.dog
[v3_req]
subjectAltName = DNS:lab.dogbank.dog,DNS:localhost,IP:127.0.0.1
EOF
    openssl req -x509 -nodes -newkey rsa:2048 -days 825 \
      -keyout "$key" -out "$crt" -config "$cnf" >/dev/null 2>&1
    rm -f "$cnf"
    ok "Certificado autoassinado gerado (o navegador vai avisar no HTTPS; HTTP funciona normal)"
  fi
  chmod 644 "$crt" "$key"
}

check_ports() {
  info "Verificando portas no Mac"
  local p who busy=""
  for p in 80 443 5432 6379 9092 29092 5672 15672 15692 8126 1389 1390; do
    # lsof sai com 1 quando a porta esta livre; com pipefail isso matava o script
    who="$(lsof -nP -iTCP:"$p" -sTCP:LISTEN 2>/dev/null | awk 'NR > 1 { print $1 }' | sort -u | tr '\n' ' ' || true)"
    case "$who" in ""|*gvproxy*|*podman*|*vfkit*|*krunkit*) ;; *) busy="$busy\n   porta $p -> $who" ;; esac
  done
  if [ -n "$busy" ]; then
    warn "Portas ocupadas por outros processos:$(printf '%b' "$busy")"
    ask_yes "Continuar mesmo assim? (os containers dessas portas vao falhar)" || exit 1
  else
    ok "Portas livres"
  fi
}

# ---------------------------------------------------------------------------
# 5. Build e subida
# ---------------------------------------------------------------------------
build_and_up() {
  # O podman-compose constroi tudo em paralelo e o SSH da maquina Podman cai
  # ("handshake failed: EOF"). Construindo um servico por vez evita isso (o cache ajuda no resto).
  info "Build das imagens, um servico por vez (primeira vez leva uns 20-40 min)"
  local svc
  for svc in $(buildable_services); do
    printf '   build %s\n' "$svc"
    compose build "$svc" >/dev/null 2>&1 || { warn "build de $svc falhou; tentando de novo com saida"; compose build "$svc" || die "build de $svc falhou"; }
  done

  # O evildog-api cria agentes efemeros usando a propria imagem; no Podman o
  # nome fica diferente do default docker.io/library/..., entao ajusta.
  local img
  img="$(podman images --format '{{.Repository}}:{{.Tag}}' | grep -E 'evildog-api:latest$' | head -1 || true)"
  [ -n "$img" ] && set_env EVILDOG_AGENT_IMAGE "$img"

  info "Subindo containers"
  # "compose up -d" as vezes fica esperando health e deixa containers em "Created".
  # Roda em segundo plano com limite de tempo e, depois, inicia o que sobrou.
  compose up -d >/tmp/dogbank-up.log 2>&1 &
  local up_pid=$! waited=0
  while kill -0 "$up_pid" 2>/dev/null && [ "$waited" -lt 240 ]; do sleep 5; waited=$((waited + 5)); done
  if kill -0 "$up_pid" 2>/dev/null; then
    warn "compose up ainda esperando apos ${waited}s; seguindo com 'podman start' nos containers parados"
    kill "$up_pid" 2>/dev/null || true
    pkill -f 'podman-compose.*up -d' 2>/dev/null || true
  fi
  start_created
}

# Servicos com "build:" no compose (os demais usam imagens prontas).
buildable_services() {
  awk '
    /^services:/ { in_services = 1; next }
    /^[a-z]/ && !/^services:/ { in_services = 0 }
    in_services && /^  [a-z0-9-]+:[[:space:]]*$/ { svc = $1; sub(/:$/, "", svc); next }
    in_services && /^    build:/ && svc != "" { print svc }
  ' docker-compose.full.yml
}

# Inicia containers que ficaram so em "Created" (dependencias esperando health).
start_created() {
  local c n=0
  for c in $(podman ps -a --filter status=created --format '{{.Names}}'); do
    podman start "$c" >/dev/null 2>&1 && n=$((n + 1))
  done
  [ "$n" -gt 0 ] && ok "$n container(s) iniciados manualmente"
  # O nginx resolve os IPs dos servicos so ao iniciar; reinicia no fim para nao pegar IP antigo (502).
  podman restart dogbank-nginx >/dev/null 2>&1 || true
}

wait_healthy() {
  info "Aguardando o DogBank responder em $HEALTH_URL (ate 10 min)"
  local i
  for i in $(seq 1 60); do
    if curl -sf -m 5 -o /dev/null "$HEALTH_URL" && curl -sf -m 5 -o /dev/null "http://localhost/"; then
      ok "Gateway respondendo"
      return 0
    fi
    printf '   %s/60 - containers healthy: %s\r' "$i" "$(podman ps --filter health=healthy -q | wc -l | tr -d ' ')"
    sleep 10
  done
  echo
  warn "O gateway ainda nao respondeu. Veja: ./subir-podman.sh status  e  ./subir-podman.sh logs nginx"
  return 1
}

show_status() {
  podman ps -a --format 'table {{.Names}}\t{{.Status}}\t{{.Ports}}' | sort
}

summary() {
  cat <<EOF

${C_GRN}═══════════════════════════════════════════════════════════════════${C_OFF}
${C_GRN}  DogBank no Podman${C_OFF}
${C_GRN}═══════════════════════════════════════════════════════════════════${C_OFF}
  App:        ${C_CYN}http://localhost${C_OFF}   (CPF 12345678915 / senha 123456)
  RabbitMQ:   ${C_CYN}http://localhost:15672${C_OFF} (dogbank / dog1234)
  Datadog:    ${C_CYN}https://app.datadoghq.com/apm/services?env=dogbank${C_OFF}

  Tambem:     ${C_CYN}https://dogbank.lab${C_OFF} (se o /etc/hosts apontar; ver ../../README)
  EvilDog:    ./subir-podman.sh token   (copia o token do operador para a area de transferencia)

  Status:     ./subir-podman.sh status
  Logs:       ./subir-podman.sh logs transaction-service
  Parar:      ./subir-podman.sh down
  Apagar tudo (inclui banco): ./subir-podman.sh clean

  Obs: o load-generator gera trafego continuo (incluindo ataques simulados e
  chamadas ao chatbot/Groq). Para pausar: podman stop dogbank-load-generator
EOF
}

# ---------------------------------------------------------------------------
case "${1:-up}" in
  up)
    check_tools
    setup_machine
    sync_clock
    setup_env
    setup_files
    check_ports
    build_and_up
    wait_healthy || true
    show_status
    summary
    ;;
  status) show_status ;;
  token)
    t="$(get_env EVILDOG_CONTROL_TOKEN)"
    [ -n "$t" ] || die "EVILDOG_CONTROL_TOKEN nao encontrado no $ENV_FILE (rode ./subir-podman.sh)"
    if command -v pbcopy >/dev/null 2>&1; then
      printf '%s' "$t" | pbcopy
      ok "Token do operador copiado. Cole (Cmd+V) em http://localhost/dashboard/evildog"
    else
      printf '%s\n' "$t"
    fi
    ;;
  fix) start_created; ok "Containers parados iniciados e nginx reiniciado" ;;
  logs)   shift; compose logs -f "$@" ;;
  down)   compose down ;;
  clean)  ask_yes "Isso apaga containers E volumes (banco, Kafka, RabbitMQ). Confirmar?" && compose down -v ;;
  *) echo "Uso: $0 [up|status|token|fix|logs [servico]|down|clean]"; exit 1 ;;
esac
