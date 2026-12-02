# =============================================================================
# DogBank - atalhos para subir a stack no Podman (macOS) com o docker-compose v2
# =============================================================================
#   make up        sobe a stack inteira (respeita depends_on/health, sem build)
#   make down      derruba (mantem volumes/dados)
#   make ps        lista containers e saude
#   make logs SVC=transaction-service
#   make build     (re)constroi as imagens, uma por vez
#   make demo      abre a demo em http://localhost:8080 numa janela do Chrome sem barra de endereco
#   make token     copia o token do operador do EvilDog para a area de transferencia
#   make synthetics  sobe o worker de Synthetics (precisa de datadog/synthetics/worker-config.json)
#   make clean     derruba e APAGA volumes (banco, Kafka, RabbitMQ)
#
# Pre-requisitos: podman, docker-compose (brew install docker-compose) e a maquina Podman rodando.
# Primeira vez / .env / certificados: ./subir-podman.sh
# =============================================================================
SHELL := /bin/bash
.DEFAULT_GOAL := help

MACHINE ?= $(shell podman machine list --format '{{.Name}}' 2>/dev/null | head -1 | tr -d '*')
export DOCKER_HOST ?= unix://$(shell podman machine inspect $(MACHINE) --format '{{.ConnectionInfo.PodmanSocket.Path}}' 2>/dev/null)
# O socket do Podman no macOS passa por um tunel SSH: builds em paralelo derrubam a conexao.
export COMPOSE_PARALLEL_LIMIT ?= 1

COMPOSE := docker-compose -f docker-compose.full.yml -f docker-compose.podman.yml
SVC ?=

help: ## mostra esta ajuda
	@grep -hE '^[a-z-]+:.*## ' $(MAKEFILE_LIST) | awk -F':.*## ' '{printf "  make %-12s %s\n", $$1, $$2}'

up: ## sobe a stack inteira
	$(COMPOSE) up -d

down: ## derruba a stack (mantem os dados)
	$(COMPOSE) down

restart: ## reinicia um servico: make restart SVC=nginx
	$(COMPOSE) restart $(SVC)

ps: ## lista containers e saude
	$(COMPOSE) ps --format 'table {{.Name}}\t{{.Status}}'

logs: ## segue os logs: make logs SVC=transaction-service
	$(COMPOSE) logs -f --tail 100 $(SVC)

build: ## constroi as imagens (uma por vez)
	$(COMPOSE) build $(SVC)

# Um endereco so para a demo: http://localhost:8080 (EvilDog sem token, so nesta maquina).
# No Chrome abre em "modo app": janela sem barra de endereco, entao nenhum DNS aparece na tela.
DEMO_URL ?= http://localhost:8080/dashboard/evildog
demo: ## abre a demo (Chrome sem barra de endereco)
	@if [ -d "/Applications/Google Chrome.app" ]; then \
	  open -a "Google Chrome" --args --app=$(DEMO_URL) --window-size=1440,900; \
	else open $(DEMO_URL); fi

token: ## copia o token do EvilDog para a area de transferencia
	@./subir-podman.sh token

synthetics: ## sobe o worker de Synthetics (Private Location)
	@test -f datadog/synthetics/worker-config.json || { echo "Falta datadog/synthetics/worker-config.json (veja docker-compose.synthetics.yml)"; exit 1; }
	$(COMPOSE) -f docker-compose.synthetics.yml up -d --no-deps synthetics-private-location

clean: ## derruba e APAGA os volumes
	@read -r -p "Isso apaga banco, Kafka e RabbitMQ. Digite 'sim' para continuar: " a; [ "$$a" = "sim" ] || exit 1
	$(COMPOSE) down -v

.PHONY: help up down restart ps logs build demo token synthetics clean
