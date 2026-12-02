#!/usr/bin/env bash
# =============================================================================
# DogBank — cenário "tail spans" (PIX de R$ 150)
# =============================================================================
#   ./tail-spans.sh status     para onde vai o R$ 150 e a saúde dos serviços do cenário
#   ./tail-spans.sh datadog    R$ 150 vai para o SPI com o SDK do Datadog (a cauda aparece)
#   ./tail-spans.sh otel       R$ 150 vai para o SPI com OpenTelemetry + Collector (a cauda some)
#   ./tail-spans.sh pix        dispara um PIX de R$ 150 (Usuário Teste → Patrícia, WolfBank)
#
#   ./tail-spans.sh opaco        (padrão) SPI, DICT e PSP recebedor sem trace: a fintech só vê
#                                as próprias chamadas e a pacs.002 tardia num trace novo
#   ./tail-spans.sh transparente  visão de laboratório: os mocks entram no trace da fintech
#                                (o que a fintech NÃO vê em produção)
#
#   ./tail-spans.sh validar    Collector sem tail sampling (tudo passa) — só para conferir a ponte
#   ./tail-spans.sh cliente    Collector "como no cliente" (padrão; é o que vai para o palco)
#
# A troca de rota é instantânea (fica na memória do bancocentral-service) e volta
# para "datadog" se o container reiniciar.
# =============================================================================
set -euo pipefail
cd "$(dirname "$0")"

ROTA_URL="http://localhost:8085/api/bancocentral/admin/rota-spi"
CPF_PAGADOR="66666666666"
CHAVE_RECEBEDOR="patricia.souza@dogbank.com"

rota() { podman exec bancocentral-service wget -qO- "$@"; }

# Usa o docker-compose v2 pelo socket do Podman (mesmo caminho do "make up"); cai no podman-compose.
compose() {
  if command -v docker-compose >/dev/null 2>&1; then
    local machine sock
    machine="$(podman machine list --format '{{.Name}}' 2>/dev/null | head -1 | tr -d '*')"
    sock="$(podman machine inspect "$machine" --format '{{.ConnectionInfo.PodmanSocket.Path}}' 2>/dev/null)"
    DOCKER_HOST="unix://${sock}" docker-compose -f docker-compose.full.yml \
      $([ -f docker-compose.podman.yml ] && printf -- '-f docker-compose.podman.yml') "$@"
  else
    podman-compose -f docker-compose.full.yml \
      $([ -f docker-compose.podman.yml ] && printf -- '-f docker-compose.podman.yml') "$@"
  fi
}

MOCKS_BACEN="dict-mock spi-mock-service spi-mock-otel psp-recebedor-mock"

recriar_mocks() {  # $1 = true (transparente) | false (opaco)
  local otel_desligado=true
  [ "$1" = "true" ] && otel_desligado=false
  # shellcheck disable=SC2086
  DOGBANK_BACEN_TRACE="$1" DOGBANK_BACEN_OTEL_DISABLED="$otel_desligado" \
    compose up -d --no-deps --force-recreate $MOCKS_BACEN
}

recriar_collector() {
  OTEL_COLLECTOR_CONFIG="$1" compose up -d --no-deps --force-recreate otel-collector
}

case "${1:-status}" in
  datadog|otel)
    rota --post-data="" "${ROTA_URL}?destino=$1"
    echo
    ;;
  status)
    printf 'Rota do PIX de R$ 150: '
    rota "$ROTA_URL" || printf '(bancocentral-service fora do ar)'
    echo
    printf 'Mocks do Banco Central: '
    if podman exec dict-mock printenv DD_TRACE_ENABLED 2>/dev/null | grep -q true; then
      echo 'transparente (entram no trace da fintech)'
    else
      echo 'opacos (caixa-preta, como em produção)'
    fi
    printf 'Config do Collector: '
    podman inspect otel-collector --format '{{join .Args " "}}' 2>/dev/null || printf '(otel-collector fora do ar)'
    echo
    podman ps -a --format 'table {{.Names}}\t{{.Status}}' \
      | grep -E 'NAMES|bancocentral-service|spi-mock|dict-mock|psp-recebedor|otel-collector' || true
    ;;
  pix)
    conta=$(podman exec dogbank-postgres psql -U dogbank -d dogbank -tAc \
      "select c.id from contas c join usuarios u on u.id = c.usuario_id where u.cpf = '${CPF_PAGADOR}'" \
      | tr -d '[:space:]')
    [ -n "$conta" ] || { echo "Conta do Usuário Teste não encontrada"; exit 1; }
    echo "PIX de R\$ 150,00: conta ${conta} (Usuário Teste) → ${CHAVE_RECEBEDOR} (WolfBank)"
    curl -s -m 20 -w '\nHTTP %{http_code} em %{time_total}s\n' -X POST http://localhost/api/transactions/pix \
      -H 'Content-Type: application/json' \
      -H "X-Idempotency-Key: pix150-$(date +%s)-${RANDOM}" \
      -d "{\"accountOriginId\": ${conta}, \"pixKeyDestination\": \"${CHAVE_RECEBEDOR}\", \"amount\": 150.00, \"password\": \"123456\"}"
    ;;
  opaco)
    recriar_mocks false
    ;;
  transparente)
    recriar_mocks true
    ;;
  validar)
    recriar_collector collector-validacao.yaml
    ;;
  cliente)
    recriar_collector collector.yaml
    ;;
  *)
    echo "uso: $0 [status|datadog|otel|pix|opaco|transparente|validar|cliente]"
    exit 1
    ;;
esac
