# Duas EC2, dois DogBanks — protocolo v3

Este protocolo substitui a topologia gerador + SUT do `external-http-v2`.
Não combine números desses protocolos como se medissem a mesma coisa.

| Máquina | Aplicação | Instrumentação | Medição |
|---|---|---|---|
| A, controle fixo | DogBank + Exchange Core 0.5.3 | Sem Agent, agente Java, fila de métricas ou programas BPF carregados | k6 local, um HTTP por trade |
| B, tratamento | Mesmo binário/imagem | SDK + Agent **ou** USM/eBPF + Agent, separadamente | Mesmo k6 local |

O botão faz `POST /lab-api/jobs`. O controlador retorna 202 e inicia um trabalho em segundo plano. Cada operação do trabalho faz `POST http://127.0.0.1:8091/api/trades/mock`; a resposta só é aceita se confirmar matching no motor. Uma chamada HTTP única contendo mil chamadas internas não serviria para observar cada trade via USM.

Em A, `strict-host.sh` recusa qualquer modo diferente de controle. B reinicia a aplicação entre condições. SDK e USM ficam separados. PostgreSQL e registry são mantidos iguais nas duas, embora o trade sintético execute no motor em memória e não numa corretora real.

## Onde nasce a medição

O cliente k6 cronometra o HTTP (envio + espera + recebimento, sem estabelecimento inicial da conexão). Os dados brutos do benchmark são registrados em tmpfs (`/dev/shm`), não exportados durante a rodada. Depois que k6 termina, B recolhe os arquivos, calcula os resumos e envia as métricas diretamente à API do Datadog. Assim, A aparece no dashboard sem Agent instalado/em execução no caminho do teste. A telemetria do SDK e do USM em B continua sendo produzida/exportada durante a rodada: esse custo faz parte dos tratamentos.

**Há custo de observação:** geração de carga, relógio, validação, serialização/compressão JSON e buffers consomem CPU/memória no host. Estão presentes em todas as condições; isso não prova custo zero nem cancela interações com a instrumentação. Exportar depois remove essa exportação da janela medida, não remove o custo de registrar os tempos. O framework e a contabilidade normal da aplicação continuam presentes; o sinal `internal_timings_enabled=false` refere-se aos cronômetros customizados do lab, não a uma auditoria de todos os relógios internos do Spring/JVM. Uma medição absoluta do custo desse observador exige outro experimento com referência independente.

## Comparação e limites

- A fica sempre limpa. Diferença de SDK/USM em B contra A inclui diferenças entre hosts físicos/VMs.
- O botão principal executa somente controle, USM/eBPF e SDK. Não há rodada extra adicionada automaticamente. A calibração adicional do piloto antigo permanece apenas nos arquivos brutos de auditoria; não integra o dashboard ou o relatório principal.
- Ordem balanceada por blocos, aquecimento excluído e carga fixa. Três condições completam um ciclo Williams a cada seis blocos. O intervalo exploratório exige ao menos seis pares; isso não é análise de poder nem prova de estabilidade.
- UI/controlador residem em B. Evite navegação e outras atividades durante a coleta. Essa assimetria e o k6 local estão documentados.
- HTTP loopback não mede NIC, rede física ou latência de exchange em produção. USM precisa demonstrar captura do tráfego real desta configuração; somente carregar programas BPF não basta.
- `bpftool prog show`, processos do Agent e estado do agente Java são verificados antes/depois. Zero programas carregados é um critério mais forte que apenas parar USM, mas não significa kernel compilado sem suporte BPF nem ausência de todos os hooks do Linux.
- Não se afirma que eBPF só captura HTTP: eBPF é uma infraestrutura do kernel. Os protocolos capturados dependem do programa e do produto; USM tem suporte específico por protocolo/versão.
- Spot, escalonamento, JIT/GC, CPU compartilhada e competição entre cliente/servidor podem produzir variação. Pilotos validam funcionamento; não provam inviabilidade do eBPF em ultra baixa latência.

## Uso HTTP

No endereço do painel, enviar JSON a `/lab-api/jobs`:

```json
{"modes":["control","ebpf","sdk"],"workload":"trade","rate":50,"repetitions":1,"warmup_seconds":5,"duration_seconds":20}
```

Isso é um smoke test (~1.000 trades medidos por condição), não uma campanha conclusiva. O endpoint responde com `id`; acompanhar `/lab-api/state` e baixar `/lab-api/results/<id>/summary.json`. O arquivo original completo permanece em `/lab-api/results/<id>/report.json` para auditoria. O ranking ordena médias observadas: não é uma classificação de segurança ou causalidade.

Credenciais ficam apenas em B, em arquivos root-only. A envia seus arquivos para B por SSH somente após a rodada, sem Agent ou chave Datadog. Ingresso público restrito ao IP do operador; recursos recebem as tags de governança.

## Infraestrutura implantada em 12/11/2026

Duas Spot `c5.large`, mesma AMI Ubuntu 24.04 e kernel `7.0.0-1014-aws`, mesma AZ `us-east-1c`. A: `i-0aa5f4ec9a09df61d`; B: `i-01f3005c9c6c50ce4`. Painel: http://3.86.191.99:8080/latency-lab. Dashboard v3: https://app.datadoghq.com/dashboard/3xh-isq-8tr. Acesso do operador limitado ao /32 registrado no inventário local ignorado pelo Git. As instâncias v2 já não existiam na consulta AWS; os arquivos históricos no S3 foram preservados.

Três imagens OCI (aplicação, registry e PostgreSQL) e binário k6 foram comparados por hash entre A/B antes do piloto. `systemd/dogbank-control.service` inicia ambos os hosts limpos no boot. `systemd/dogbank-bench.service` roda somente em B. Credenciais temporárias AWS não são copiadas para o código nem para os hosts; o acesso S3 usa o instance profile existente.
