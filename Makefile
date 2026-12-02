# Atalho: repassa qualquer alvo para o Makefile da stack (instrumented/docker/dogbank).
#   make up | down | ps | logs SVC=... | demo | token | help
.DEFAULT_GOAL := help
%:
	@$(MAKE) --no-print-directory -C instrumented/docker/dogbank $@
