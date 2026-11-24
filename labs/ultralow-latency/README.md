> **Topologia atual v3:** duas EC2 com DogBank, A controle fixo e B SDK/USM, cliente HTTP local em cada uma. Veja [plano e metodologia v3](DUAL-HOST-PLAN.md). Os blocos abaixo descrevem o protocolo v2 histórico e não devem ser usados para interpretar os novos resultados.

# DogBank — broker e laboratório de latência

Implantação em 11/11/2026. Base `origin/main` em `63f0517`, branch
`codex/ultralow-latency-lab`.

Papers do estudo: [português](https://datadoghq.atlassian.net/wiki/x/TYC2uwE)
e [inglês](https://datadoghq.atlassian.net/wiki/x/H4LHuwE).
O piloto `b3f45c3b5593` usa k6; a migração para Vegeta é uma proposta
documentada, ainda não implementada. Resultados brutos, dependências baixadas
e credenciais locais ficam fora do Git em `results/`, `artifacts/` e `.env`.

## Protocolo histórico: `external-http-v2`

Esta seção substitui o desenho dos pilotos históricos abaixo. Não combinar suas
amostras com `2b7c15b7b835`: a imagem e o tratamento dos cronômetros mudaram.

Os três cenários principais são **controle**, **Datadog USM/eBPF + Agent** e
**SDK Java Datadog + Agent**. Todos usam o mesmo binário, kernel, fluxo de trade e
medição HTTP pelo k6 na outra EC2. O runner grava os dados e publica no Datadog
depois da rodada. Essa publicação não fica no caminho da requisição do SUT.

| Cenário | Agent | Java SDK | BPF antes/depois | Fila por trade | Cronômetros do lab no motor |
|---|---|---|---|---|---|
| `control` | Não | Não | Zero | Não | Desligados |
| `ebpf` | Sim | Não | USM ativo | Não | Desligados |
| `sdk` | Sim | Sim | Zero | Não | Desligados |
| `agent` (diagnóstico) | Sim | Não | Zero | Não | Desligados |
| `async-metrics` (diagnóstico) | Sim | Não | Zero | Sim, worker UDP | Desligados |
| `internal-timers` (diagnóstico) | Não | Não | Zero | Não | Ligados |

O diagnóstico `async-metrics − agent` estima o incremento de alocação/enqueue e
worker com o coletor presente; `agent − control` estima o coletor nesta configuração.
`internal-timers − control` estima os cronômetros comuns do lab pelo HTTP externo.
São efeitos condicionais; não pressupor aditividade. SDK-runtime é outro diagnóstico.
Nenhuma medição é literalmente livre de observador: mantemos validação, contador de
execuções e o comportamento normal do motor/HTTP. O relógio de `executedAt` continua
parte da resposta. O gerador também tem custo próprio, comum entre os tratamentos.

Suporte BPF no Linux continua compilado. Zero no inventário significa ausência de
programas BPF visíveis nas verificações antes/depois, não ausência da capacidade do
kernel nem prova contínua. As políticas do host são iguais entre tratamentos.
USM pode executar programas nos hooks atingidos pelo workload; não é só um worker
assíncrono fora do caminho. Custo positivo não implica automaticamente inviabilidade
para trading: comparar magnitude, caudas e orçamento de latência definido previamente.

O planejamento usa um crossover de Williams: com três tratamentos, **6 blocos**
cobrem todas as ordens; 12/18/... repetem ciclos. O relatório informa se posições
e transições dentro dos blocos estão balanceadas. Seleções maiores precisam de ciclos
apropriados (n blocos se n par; 2n se n ímpar). Ciclos incompletos aparecem como tal.
Transições entre blocos não têm balanceamento garantido. O resultado é sempre
exploratório: seis blocos permitem exibir um bootstrap preliminar, não um selo de
poder estatístico. Não há alegação de equivalência ou de custo zero. Para uma coleta
confirmatória, predefinir margem relevante, precisão/poder, condições de estabilidade,
taxas e quantidade de ciclos; repetir em períodos distintos.

O gate v6 verifica processos/container do Agent, argumento exato do Java agent,
quantidade de Java agents, taxa limite de traces, timers, kernel, imagem, contagens de
execuções e inventário BPF. USM precisa estar Running antes da carga. SDK usa
`DD_TRACE_SAMPLE_RATE=1` e `DD_TRACE_RATE_LIMIT=100000`, acima da carga admitida de
500 req/s. A troca usa parada ordenada da JVM antes do Agent. Há espera de flush
fora da carga, mas **não se declara entrega integral no backend** apenas por counters
de atividade. Async exige fila vazia e accepted=sent=execuções após drenar; UDP sent
ainda não é confirmação do Datadog. Tags `study_id` e `round_id` permitem investigar.

Preservamos JSON bruto compactado do k6, inclusive aquecimento e tempos de conexão,
CSV com ID da requisição, summaries, hashes e contadores antes/depois. CPU steal é
uma amostra agregada de aquecimento+medição; zero não garante host isolado.
O workload continua sintético, serializado, sem journal, sobre HTTP/Spring/Spot,
com Postgres/registry de fundo compartilhados com o fluxo de investimentos. Não é
benchmark puro de matching, nem evidência da configuração de bolsas em produção.

Validação funcional v2: campanha `bab5df99eb10`, seis modos, um bloco,
20 req/s, 5 s de aquecimento e 10 s de medição por modo. Foram **1.204
requisições medidas**, seis gates aprovados e 18 arquivos de amostras/summary/raw
baixados e conferidos por SHA-256. O Datadog retornou 301 execuções do diagnóstico
assíncrono (incluindo aquecimento), igual ao contador enviado nessa rodada.
As três séries principais foram consultadas no novo dashboard. Este smoke não
tem ordem balanceada nem aquecimento suficiente para estimar overhead.
Evidências: `external-v2-manifest.json` e `results/bab5df99eb10/`.
O botão Datadog da interface abre o painel `h6s-cqe-fwh` com a campanha e janela
corretas; o painel antigo permanece disponível para os pilotos históricos.
Backup da versão atual: `campaigns/source/dogbank-external-v2-final.tar.gz`.

## Acesso e infraestrutura

- Broker: http://54.159.172.25:8080/broker
- Campanhas: http://54.159.172.25:8080/latency-lab
- Runner/UI: `i-0735effb11a4102e8`, privado `172.31.91.15`.
- Aplicação: `i-005a463f9d2e2cb4b`, privado `172.31.88.203`.
- Dois `c5.large` Spot, `us-east-1c`, Ubuntu 24.04, kernel `7.0.0-1014-aws`.
- Containers Podman rootful; k6 nativo no runner separado.
- Backup privado S3: `dogbank-latency-369042512949-20261111205127`, `campaigns/*`.

CPU fixa evita a variável de créditos da T3. Spot continua sujeito a interrupção;
virtualização pode acrescentar jitter. A primeira dupla c6a foi interrompida por
falta de capacidade Spot e substituída. IPs públicos podem mudar na substituição.

UI HTTP e SSH aceitam somente `177.25.83.193/32` no Security Group. Porta 8091 e
SSH interno do SUT aceitam o SG do runner. Banco sem ingresso público. A UI é de
demonstração com acesso restrito por rede e não tem login.

Tags verificadas em instâncias, volumes, interfaces, solicitações Spot, SGs,
key pair, bucket, role e instance profile:

```text
team=mid-market
region=Latam
engineer=Pedro Schawirin
project=dogbank-latency
environment=lab
managed-by=codex
aws-region=us-east-1
ts_creator=pedro.schawirin@datadoghq.com
ts_team=cmse
```

O e-mail foi confirmado na identidade STS. A role permite listar o bucket,
ler/gravar `campaigns/*` e consultar solicitações Spot. Segredos não são versionados.
Inventário e chave SSH local ficam no diretório ignorado `artifacts/aws/`.

## Broker fictício

`/broker`: carteira inicial US$ 100.000, compras/vendas inteiras, posições, preço
médio, resultado realizado/não realizado, histórico e CSV. Sem saldo negativo ou
venda sem posição. A carteira usa USD.

DDOG, NVDA, MSFT, AAPL, AMZN, GOOGL, META, TSLA e AMD vêm salvos. É possível buscar,
adicionar até 15 tickers e remover os que não têm posição. Faixa de cotações
contínua com preço e variação; gráfico com série de referência do ativo.

Yahoo Finance é consultado fora da aplicação medida, a cada 60 s, pelo endpoint
público de chart. Fonte, horário e cache desatualizado aparecem na tela. Não é um
feed de bolsa com SLA: falhas usam cache identificado ou série explicitamente
sintética. Também há seleção de modo sintético. Sem promessa de preço em tempo real.

O robô alterna compra/venda conforme a posição, em rodízio pelos tickers escolhidos,
com intervalo 2–60 s, quantidade e limite de ordens. Desliga no limite/erro e sempre
reinicia desligado. Não representa estratégia de investimento.

Ordens chamam `POST /api/trades/mock` no Java e exigem confirmação `simulated`,
`FILLED`, motor `exchange-core` 0.5.3 e ID da contraparte efetivamente casada.
Risco e matching são executados pelo motor; contas e liquidez são virtuais, sem corretora/bolsa. A carteira fica no runner, fora do
caminho cronometrado no servidor. Latência manual inclui conexão HTTP runner→Java;
não tem a mesma definição da métrica k6 abaixo.

Durante campanhas, robô, ordens manuais, troca de cenários e atualização de preços
ficam pausados/bloqueados. Um robô habilitado retoma depois; os testes de instalação
o deixaram desligado. Carteira e lista são persistidas em disco e S3.

## Matriz experimental

| Modo | Agent | Java agent | USM/eBPF | Métrica customizada por execução |
|---|---|---|---|---|
| `control` | Não | Não | Não; inventário BPF vazio | Não |
| `sdk` | Sim | Sim | Não; inventário BPF vazio | Não |
| `ebpf` | Sim | Não | Sim | Não |
| `async-metrics` | Sim | Não | Não; inventário BPF vazio | Fila + worker UDP |
| `agent` (diagnóstico) | Sim | Não | Não | Não |
| `sdk-runtime` (diagnóstico) | Sim | Sim, runtime/JMX | Não | Não |

Datadog Agent 7.85.4 fixado por digest no host; `dd-java-agent` 1.57.0 fixado por
versão e SHA-256 em `prepare-sdk.sh`. Sampling 100%. Profiling, AppSec, IAST, DSM,
Dynamic Instrumentation, logs injection e Remote Configuration desligados.
Controle inicia JVM sem `-javaagent`.

USM observa protocolos no host; SDK cria spans internos. São coberturas distintas.
Diferenças contra controle incluem o Agent. Adicione `agent` para estimar incremento
sobre o coletor básico; `sdk-runtime - sdk` compara runtime/JMX.

Assíncrono: um objeto oferecido a `ArrayBlockingQueue` limitada a 4096, worker
formata e envia DogStatsD UDP. `offer` não espera espaço, mas usa sincronização e
alocação: custo no hot path não é zero por definição. Métrica
`dogbank.lab.executions`, tags de tipo/instrumento; contadores aceitas/enviadas,
descartadas/falhas em `/api/latency/status`.

## Controle sem programas BPF

Suporte no kernel não equivale a programas carregados. A AMI tinha programas de
políticas systemd mesmo sem Datadog. Mantemos o MESMO kernel nos tratamentos e
exigimos inventário vazio fora do USM.

`configure-clean-host.sh --apply` registra inventário inicial e desativa nas oito
unidades systemd observadas as políticas de rede/dispositivos que criavam BPF.
Reduz o isolamento dessas unidades: SOMENTE hosts dedicados e descartáveis.
Requer reboot. Não aplicar a servidor compartilhado. Para restaurar, remover
`/etc/systemd/system/*.service.d/99-dogbank-lab-no-bpf.conf`, executar
`systemctl daemon-reload` e reiniciar, com o laboratório parado.

`strict-host.sh` usa rede do host e cgroups desabilitados para aplicação, registry
e banco. Agent tem PID do host e privilégios idênticos em todos os seus modos.
`remove-agent-device-filter.py` identifica o cgroup exato do container e remove
somente seu filtro OCI de dispositivos. Não remove programas desconhecidos.
Isso também ocorre no modo eBPF; depois USM/system-probe carrega seus programas.

Cada rodada valida inventário antes/depois, kernel, modo e Java agent. O piloto
observou zero programas no controle/SDK/assíncrono e 644 no USM. O sysctl
`unprivileged_bpf_disabled` não serve como prova de ausência e não foi usado assim.
Veja [pesquisa-ebpf.md](pesquisa-ebpf.md) sobre Linux/PUMA/Falcon.

## Campanha pela interface

1. Abra `/latency-lab`, escolha trades no Exchange Core ou fluxo de investimento.
2. Selecione controle e tratamentos. Padrão: quatro principais, cinco blocos,
   aquecimento 60 s, medição 120 s, 50 requisições/s.
3. Inicie. Cada bloco embaralha todos os modos com seed salva.
4. Acompanhe média, p95/p99, delta pareado e intervalo de confiança. Baixe relatório
   JSON, resumo k6 e CSV gzip por requisição na tela.

O padrão dura pelo menos uma hora mais reinícios. Não alterar host/build/config
na campanha. Repetir em horários diferentes ajuda a observar ruído da infraestrutura.

Trade: DDOG BUY 1 com preço fixo 100 para `/api/trades/mock`, sem consulta Yahoo ou
escrita da carteira no hot path. Investimento: aporte CDI 100 para
`/api/investments/subscribe`, inclui mock HTTP e PostgreSQL. Atraso artificial do
mock é zero no lab e continua 80 ms por padrão na demo original. Não misturar os
dois workloads na mesma análise.

k6 usa chegada constante e conexões aquecidas em cenário contínuo. Trend
`operation_latency` registra apenas após aquecimento: envio, espera e recebimento
HTTP, excluindo estabelecimento da conexão. JSON preserva também métricas de
conexão/bloqueio. Duração usa relógio local ao gerador.

Erros HTTP/checks, iterações descartadas, timeout, interrupção Spot, inventário
incompatível, falhas da fila/Agent ou ausência de traces SDK invalidam resultados.
Inventários, instrumentação, contadores do Agent e steal de CPU são salvos.
Consulta Spot periódica ocorre no runner. Percentis agrupam requisições válidas;
incerteza da média usa bootstrap das diferenças POR BLOCO, não requisições como
experimentos independentes. Menos de cinco blocos é evidência insuficiente.
Poucas amostras limitam p99.9; intervalo incluindo zero não prova custo zero.

O piloto curto confirma integração; não estabelece overhead estável. HTTP/Spring,
rede virtualizada e Spot não reproduzem matching engine de microssegundos ou a
configuração interna da B3. APM e USM oferecem visibilidade diferente.

## Operação e reprodução

SUT: `/opt/dogbank/labs/ultralow-latency`. Runner: `/etc/dogbank-lab/config.json`,
serviço `dogbank-bench`, resultados `/var/lib/dogbank-lab/results`, carteira no
diretório pai. Restaura relatórios/carteira S3; marca campanhas interrompidas.
Substituir Spot exige atualizar IPs, SSH, manifestos e tags.

```bash
cd /opt/dogbank/labs/ultralow-latency
sudo ./strict-host.sh control up
sudo ./strict-host.sh control status
```

`up` reinicia stack e limpa SOMENTE o banco de demonstração do laboratório.
UI usa esse lançador. `ec2-bootstrap-sut.sh` prepara imagens/SDK, `.env.example`
documenta segredos. `lab.sh` e overlays Compose atendem pilotos locais Podman;
não substituem a política `strict-host.sh` da EC2 com inventário BPF vazio.
`docker-compose` é provider para socket Podman, sem Docker Engine.

Frontend: Node 20, `npm ci`, `REACT_APP_LATENCY_LAB_ONLY=true`,
`REACT_APP_LATENCY_LAB_ENABLED=true`, `GENERATE_SOURCEMAP=false`, `npm run build`.
Lab não inicia RUM. Build normal preserva app bancário e pode abrir o broker na
tela de investimentos com `REACT_APP_LATENCY_LAB_ENABLED=true`.

Piloto de trades `427a3ba27f84`: quatro rodadas válidas, 451 requisições medidas
por cenário, sem erros/iterações descartadas. Assíncrono: 751 métricas enviadas
(inclui aquecimento), 751 recebidas no DogStatsD, zero perdas/erros observados.
O relatório preserva o gate v2 usado; o gate v3 também exige USM `Running`, estado
confirmado neste piloto. Não usar esse piloto para concluir overhead estável.

Build Maven Java 21, build CRA, três testes Java do motor e quatorze testes Python de estatística/carteira/validação/exportação passaram.
Frontend conserva avisos de lint preexistentes no restante da aplicação.

```bash
python3 -m unittest discover -s labs/ultralow-latency -p 'test_*.py' -v
```

FinOps, com credenciais AWS atuais da conta correta:

```bash
python3 labs/ultralow-latency/aws_lab_state.py inspect
# Encerra somente as duas EC2 do manifesto; preserva S3 e recursos de suporte.
python3 labs/ultralow-latency/aws_lab_state.py terminate-compute
```

Não há desligamento automático. EC2 ligada gera custo; armazenamento e recursos
preservados devem ser revisados ao encerrar o estudo.


## Dashboard compacto e troca de cenário

A tela `/broker` ocupa a altura da janela em desktop. Lista de ativos, histórico e
painéis têm rolagem própria; abas alternam **Nova ordem / Robô** e **Execuções /
Posições**. Em telas pequenas o layout passa a uma coluna. O laboratório também
foi compactado: configuração e detalhes avançados ficam recolhidos.

O seletor **Cenário do backend**, presente nas duas telas, permite controle, SDK,
eBPF, métricas assíncronas e os dois diagnósticos. O estado mostrado é validado no
servidor: JVM, métricas customizadas, kernel e inventário BPF. Durante a troca o
estado fica não validado e ordens pausam. Uma falha não deixa o cenário antigo
aparecendo como ativo. Novo teste garante recusa de execução em estado desconhecido.

A troca reinicia os serviços via Podman; não exige reboot do Linux. A política de
host limpo foi preparada uma única vez, mantendo suporte eBPF no kernel. Desativar
USM é remover seus processos/programas e verificar inventário vazio, não recompilar
o kernel ou usar apenas o sysctl de BPF não privilegiado. O SDK requer reinício JVM.
Trades e investimentos compartilham o mesmo serviço Java; eBPF tem escopo do host.

**Comparar os três** abre configuração curta e inicia controle/SDK/eBPF em sequência,
com aquecimento, medição, repetições e ordem aleatória por bloco. Usa as duas EC2
existentes (runner + SUT), conforme escolha do usuário. O broker mostra andamento;
relatórios ficam em `/latency-lab`. Combinações paralelas no mesmo host são recusadas
pela API: não seriam controles independentes de eBPF. Paralelismo isolado exigiria
três SUTs mais runner, e replicação/troca dos tratamentos entre hosts para evitar
confundir efeito da instrumentação com diferença de máquinas. Nenhuma EC2 adicional
foi criada nesta atualização.

## Motor Exchange Core integrado

[Exchange Core](https://github.com/exchange-core/exchange-core), Apache-2.0, foi
integrado pela release publicada no Maven Central `exchange.core2:exchange-core:0.5.3`.
O repositório tinha 2.669 estrelas e último push em 08/10/2023 na consulta de
11/11/2026: conhecido, mas popularidade não substitui validação. Não usamos o
`0.5.4-SNAPSHOT` do master. A cópia de avaliação ignorada não participa do build.

A integração usa matching e risco reais, livro DIRECT, ring buffer 1.024, grupos de
64, espera BLOCKING, um processador de risco e um de matching. Journal/snapshot
estão desabilitados. A configuração cabe nas duas vCPU disponíveis; não reproduz
as condições dos benchmarks de microssegundos publicados pelo projeto.

Cada trade insere uma contraparte GTC sintética e envia uma IOC oposta. O gateway
serializa esse par para validar quantidade, preço e ID da contraparte antes de
responder FILLED. Contas 1001/1002 têm fundos virtuais finitos; preço tem passo
0,0001 USD. Há nove símbolos pré-carregados e limite de cem no motor. A carteira
visível continua no runner e não integra a contabilidade interna do motor. A
campanha usa DDOG BUY 1 a USD 100, sem depender do Yahoo no caminho medido.

Três testes Java validam compra/venda, 40 execuções concorrentes sem duplicação,
livro vazio, conservação de saldos e recusa de entradas inválidas. Não equivalem a
certificação de corretora nem cobrem falhas/crash recovery de uma bolsa.

Para Java 21, o POM fixa o Chronicle BOM `2.25ea60`: a dependência antiga do motor
falhava em `FileChannelImpl.unmap0`. O Dockerfile e o Surefire usam os mesmos
exports/opens de módulos para Chronicle, disponíveis no repositório. Todas as
modalidades usam a mesma imagem e `-Xms512m -Xmx512m -XX:+UseG1GC`.

### O que os tempos representam

- **HTTP**: `http_req_duration` no k6 após aquecimento; envio, espera e recebimento,
  sem estabelecimento TCP. Fonte comum aos três cenários.
- **Comando do motor**: envio da IOC até confirmação de matching, incluindo fila,
  risco inicial e instrumentação do span quando SDK está ativo. Não mede somente
  CPU do matching nem garante término da liquidação final R2.
- **Venue**: espera no gateway, preparação da contraparte e comando IOC.
- **Manual na UI**: HTTP do broker Python ao Java, incluindo abertura de conexão;
  comparar somente com outras ordens manuais de mesma definição.

Os timers internos e a API de anotação `dd-trace-api` existem em todos os modos;
sem Java agent a anotação é inerte. Portanto o controle é sem Agent/SDK carregado/
programas BPF, mantendo os mesmos timers e código de negócio. Não é um binário sem
qualquer chamada de medição. O delta SDK inclui também instrumentar os spans
`dogbank.trade.execute` e `dogbank.engine.match`.

Gate v5 registra a imagem Podman e exige a mesma em todas as rodadas; valida versão
do motor, contagem exata de execuções versus checks de trades incluindo aquecimento,
e um tempo do motor/venue por requisição medida. Preserva inventários BPF antes e
depois, Agent/SDK, erros, iterações perdidas e CPU steal. Pilotos antigos com resposta
automática ficam no histórico e não são agregados ao Exchange Core.

## Datadog

[Painel da comparação](https://app.datadoghq.com/dashboard/kpy-xpu-kk3), criado pelo
MCP na organização DogBank, usa o filtro `study_id` para selecionar uma campanha.
Troque `study_id` para outra campanha e inclua a duração completa na janela temporal.
A UI do DogBank também tem o link **Dashboard Datadog**, já com `study_id` e
janela temporal da campanha de trades mais recente. Ao concluir, a janela fica
fixa para que o piloto continue visível quando aberto em outro dia.

O runner publica amostras e gauges somente DEPOIS do trecho cronometrado de cada
rodada. Assim há referência externa até no controle, sem instalar coletor no SUT.
Configuração `datadog_env` aponta para `/etc/dogbank-lab/datadog.env`, root 0600,
com DD_API_KEY/DD_SITE. Não incluir esse arquivo em snapshots. A autenticação MCP
é usada para criar/ler o dashboard; o intake do runner usa apenas a API key.

Métricas `dogbank.bench.*` têm `study_id`, `scenario`, `engine`, `workload`, `pilot`,
`source:external-runner`, `env:latency-lab`. Distribuições HTTP/engine_command/venue
contêm amostras reais por requisição. Gauges `round.*` registram estatísticas e
qualidade por `block`; `summary.*` é UM snapshot ao final com percentis dos CSVs
agrupados, delta pareado e IC95%. Contagens usam último valor, sem somar gauges;
percentis não são média dos percentis das rodadas. O painel mostra tabelas de
resumo/incerteza, séries de médias e qualidade por bloco. Histogramas não foram
incluídos porque o renderer MCP retornou vazio em duas tentativas; os dados brutos
continuam nos CSVs e no intake de distribuições.

SDK gera spans servlet/Spring e os dois spans do motor, confirmados no APM. USM
oferece observação de protocolo, sem os mesmos spans Java internos. Contagens de
spans indexados representam retenção/amostragem e NÃO substituem o total k6.
Recebimentos HTTP 202 da exportação ficam no report.json; erros de exportação são
separados de invalidade da medição e devem ser investigados antes de usar o painel.

O MCP conseguiu criar o painel. A edição do painel inicial de smoke retornou
`base_revision_required`, pois o schema exposto omite o argumento da revisão;
criamos o painel final separado, com filtro correto e layout compacto. O painel
inicial `e37-egw-fwq` e o painel da tentativa interrompida `62v-w6u-bbh`
não são as referências desta campanha.

## Campanhas e recuperação

Smoke Exchange Core `71c699340421`: controle, 51 requisições medidas e 101 execuções
incluindo aquecimento, rodada válida, exportação 202 e média confirmada por consulta
MCP. Campanha `2b7c15b7b835`: três blocos aleatórios completos, seed 20261111,
controle/SDK/eBPF, 20 req/s, aquecimento 60 s e medição 20 s por rodada; cerca de
1.200 requisições medidas POR cenário. Consulte `report.json` para resultado final.

A tentativa `dc8ce2c3fb8f` foi interrompida no início da sétima rodada: o
`fwupd.service`, ativado pelo timer de firmware, carregou um `sd_devices` durante
a rodada SDK do bloco 2. O gate invalidou a rodada e recusou o próximo controle.
O relatório original foi preservado. A política do fwupd foi alinhada às demais
unidades nos DOIS hosts, o serviço reiniciado e inventário vazio verificado. A
campanha nova começa do zero com a mesma política em todos os tratamentos.

Três blocos são um piloto: requisições no mesmo bloco não são réplicas independentes,
e o IC bootstrap com três pares é preliminar. O mínimo de cinco no gate estatístico
é apenas um piso, não garantia de poder; dimensionar próximas campanhas pela
variância observada e pelo menor efeito de interesse. Não tirar conclusão de
custo zero de um IC incluindo zero. Spring/HTTP/Spot não sustentam generalizações
para uma bolsa ou trading de microssegundos.

Pilotos anteriores `427a3ba27f84`, `c010b8feb9c9` e `6dc0f21694a2` validaram UI,
assíncrono e troca de modos com o mock legado. Não misturar com o novo motor.

Snapshot das fontes sem `.env`, resultados ou chaves:
`campaigns/source/dogbank-lab-20261111-exchange-core.tar.gz`, no bucket privado.
Para recuperar em outro PC, obter o DogBank base `63f0517` e extrair o snapshot na
raiz do checkout. Inclui fontes frontend/Java, POM atualizado, laboratório,
configuração de build e JSON do dashboard. O SHA-256 fica nos metadados do objeto.
Dependências são reinstaladas pelos manifests; SDK e Agent seguem versões fixadas.
Resultados JSON/resumos/CSV ficam em `campaigns/<study_id>/`, separadamente.

### Próxima etapa para inferência mais forte

1. Definir antes da coleta o menor aumento relevante (por exemplo, orçamento em µs
   ou percentual) e a métrica primária: média HTTP, média comando ou cauda. Não
   escolher apenas a métrica que mais favorece a hipótese depois de olhar os dados.
2. Usar a variância ENTRE blocos do piloto para dimensionar repetições e duração.
   Repetir em períodos diferentes, balancear a posição de cada cenário na ordem
   dos blocos (por exemplo, as seis permutações dos três modos) e verificar
   estabilização de JIT/GC; aquecimento
   fixo de 60 s não demonstra sozinho estado estacionário.
3. Executar uma curva de carga aberta (incluindo taxas maiores que os 20 req/s do
   piloto), registrando filas, erros e perdas. Um efeito em baixa utilização não
   prevê overhead próximo à saturação.
4. Incluir `agent` e `async-metrics` para separar custo do coletor, SDK e fila/worker.
   Não comparar SDK com USM como se produzissem a mesma cobertura de observação.
5. Para alegações sobre ultra baixa latência, usar CPU dedicada, controlar scheduler,
   afinidade/NUMA/frequência e medir o protocolo/engine alvo. Este gateway sincronizado,
   liquidez sintética e HTTP/Spring em Spot medem um workload de laboratório.
6. Continuar rejeitando rodadas com estado divergente e publicar também as falhas;
   não remover outliers sem regra previamente definida. Arquivar versões, configuração,
   seed, inventários e CSVs com os resultados.

### Tags do coletor e rastreabilidade do piloto

As métricas comparativas usam tags explícitas do exportador externo e os spans
Java usam atributos próprios `@study_id`, `@scenario`, `@engine`. O Agent interpreta
`DD_TAGS` como lista separada por espaços; a configuração usada neste piloto tinha
vírgulas e criou uma tag de host combinada, inadequada para filtrar cenários. As
séries de referência do benchmark e os atributos Java não dependem dessa tag.

Após concluir a coleta, o lançador foi corrigido para tags de host estáveis
`project:dogbank-latency engine:exchange-core-0.5.3`. Cenário e campanha permanecem
nos dados do runner e no Java, evitando herança de tags de rodadas anteriores no
mesmo hostname. Essa correção só se aplica às execuções seguintes; os dados já
coletados não foram reetiquetados. O manifesto preserva a configuração usada no piloto.
[Formato oficial das variáveis do Agent](https://docs.datadoghq.com/agent/guide/environment-variables/).

## Resultado do piloto Exchange Core — 11/11/2026

Estudo `2b7c15b7b835`, 22:40:44–22:56:38 UTC, nove rodadas válidas, 3.608 ordens
medidas. Os 19 arquivos (relatório, nove CSVs e nove resumos) foram baixados e
verificados; média/mediana/p95/p99 foram recalculados com a biblioteca estatística
Python e coincidiram com o relatório. As mesmas métricas do snapshot final foram
consultadas pelo MCP no Datadog e coincidiram com os CSVs.

| Cenário | Ordens medidas | HTTP média (ms) | HTTP p95 (ms) | HTTP p99 (ms) | Comando motor média (ms) |
|---|---:|---:|---:|---:|---:|
| Controle | 1.202 | 4,712 | 8,538 | 12,760 | 1,580 |
| eBPF/USM + Agent | 1.203 | 4,724 | 9,417 | 13,712 | 1,463 |
| SDK Java + Agent | 1.203 | 5,549 | 9,978 | 16,378 | 1,810 |

Delta HTTP pareado por bloco versus controle:

- SDK: +836,7 µs (+17,76%), IC95 bootstrap preliminar +701,2 a +905,9 µs.
- eBPF: +11,5 µs (+0,24%), IC95 preliminar −82,3 a +133,5 µs. Inclui zero:
  não foi possível distinguir o efeito do ruído deste piloto; não significa custo zero.

Sem erros, iterações perdidas ou CPU steal registrado. Imagem e kernel constantes,
controle/SDK com zero programas BPF antes/depois, eBPF com 644 e USM Running. Cada
rodada confirmou a contagem de execuções incluindo aquecimento. Exportação de todas
as amostras e gauges retornou 202, inclusive 67 séries no snapshot final. APM confirmou
spans internos com atributos da campanha; USM publicou métricas HTTP reais.

São somente três pares. Além disso, a randomização desta seed colocou SDK por último
nos três blocos: o piloto não separa bem uma possível tendência temporal desse efeito.
Não usar o intervalo curto observado como prova causal definitiva ou extrapolar para
B3, Falcon, outros hosts/cargas, persistência ou matching de microssegundos. O gate
marca evidência insuficiente; as próximas campanhas devem balancear ordem e ter mais
blocos, duração e níveis de carga conforme o protocolo acima.

`experiment-manifest.json` preserva a imagem, JDK, plano, hashes dos 19 resultados e
fonte exata do lançador usado na medição, incluindo a configuração anterior das tags
do Agent. Os ajustes posteriores de metadados/links/validação estão identificados.

## Leitura rápida da metodologia e painel do piloto

[Resultado do piloto — barras e tabela](https://app.datadoghq.com/dashboard/5s2-f5n-rm8?from_ts=1794436814000&to_ts=1794437858000&live=false).
As consultas desta visão usam janela fixa e estudo concluído, sem depender do filtro
`study_id` nem de “última hora”. O painel `62v-w6u-bbh`, mostrado na captura com
resumos vazios, aponta para a tentativa interrompida `dc8ce2c3fb8f`; não usá-lo como
resultado consolidado. A UI oferece **Resultado do piloto** e **Campanha no Datadog**.
O segundo link continua dinâmico para os próximos ensaios.

O eBPF não existe apenas na rede: programas podem ser anexados a tracepoints,
kprobes, cgroups e caminhos de pacotes. Nosso tratamento específico é Datadog USM.
Desligar aqui significa parar o produtor e remover seus programas/attachments,
mantendo o mesmo kernel. Os hooks e a pilha normal do Linux permanecem; não há
alegação de remover todo custo interno do kernel. `bpftool` registra o inventário
antes/depois, sem comprovar ausência contínua de programas transitórios entre as
inspeções. O host deve continuar dedicado e com a política documentada.

| Cenário | Coleta no servidor medido | eBPF | Cobertura com Exchange Core |
|---|---|---|---|
| Controle | Sem Agent/Java agent/exportação por trade; timers comuns | Inventário zero antes/depois | Medido: 3 rodadas |
| Assíncrono + Agent | Trade aloca/enfileira; worker publica DogStatsD UDP | Previsto: zero | **Pendente*** |
| SDK + Agent | Spans Java e envio pelo coletor | Inventário zero antes/depois | Medido: 3 rodadas |
| USM + Agent | Programas nos hooks e processamento do coletor | 644 antes/depois | Medido: 3 rodadas |
| Agent isolado | Só coletor, sem SDK/USM/fila customizada | Previsto: zero | **Pendente*** |

O runner separado mede HTTP e publica resultados DEPOIS de cada rodada em todos
os cenários. Isso dá visibilidade Datadog ao controle sem adicionar exportação no
trade. O cenário assíncrono testa outra hipótese: a fila também tem custo no hot
path e compete por CPU/memória, embora o envio ocorra em outro thread.

**\* Lacunas explícitas:** o assíncrono funcionou no mock anterior, mas falta rodá-lo
na matriz comparável do Exchange Core. Falta medir Agent isolado para separar custo
do coletor. SDK+runtime/JMX também é diagnóstico ainda pendente. A existência dos
botões não significa que esses resultados já foram coletados. Os três blocos atuais
continuam um piloto, com a limitação de ordem já registrada; não são conclusão de
custo zero nem prova de comportamento de uma bolsa. Os cenários devem continuar
sequenciais nas duas EC2, sob o mesmo motor, kernel, carga e aquecimento.

Fonte do ciclo BPF: [documentação do kernel](https://docs.kernel.org/bpf/libbpf/libbpf_overview.html).

Snapshot atualizado desta revisão de visualização/metodologia:
`campaigns/source/dogbank-lab-20261111-readable-dashboard.tar.gz`, no mesmo bucket
privado. Preserva também `datadog-pilot-dashboard.json` e o novo atalho na interface.
O snapshot original do motor permanece disponível separadamente.
