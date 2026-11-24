# eBPF no Linux e em sistemas de negociação

Pesquisa em 11/11/2026, baseada em documentação pública primária.

**Resposta direta:** Linux pode trazer suporte a eBPF no kernel sem ter observação
Datadog ativa. O que importa para o experimento é quais programas foram carregados,
onde estão anexados e quais eventos do workload os executam.

## Quatro perguntas diferentes

| Pergunta | Evidência a verificar no host |
|---|---|
| O kernel suporta eBPF? | Configuração `CONFIG_BPF`, `CONFIG_BPF_SYSCALL`, recursos/JIT e `bpftool feature probe kernel` |
| Quem pode carregar programas? | Capabilities, políticas e `kernel.unprivileged_bpf_disabled` |
| Há programas carregados? | `sudo bpftool prog show`, incluindo programas de outros agentes |
| Eles estão no caminho observado? | Links, attachments em rede/cgroup e hooks; logs/estado do coletor e tráfego real |

Não há uma resposta universal para toda distribuição/AMI. BTF também deve ser
verificado quando a ferramenta usa CO-RE; sua presença isolada não comprova coleta.
O ciclo de vida documentado pelo kernel separa carregamento de attachment: o
programa carregado começa a fazer trabalho útil nos hooks aos quais é anexado.
[Linux: libbpf e ciclo de vida](https://docs.kernel.org/bpf/libbpf/libbpf_overview.html).

`kernel.unprivileged_bpf_disabled=1` ou `2` restringe chamadas não privilegiadas;
isso não prova que eBPF esteja indisponível para um Agent com os privilégios
necessários nem que programas já existentes desapareceram. O valor 1 é irreversível
durante aquele boot; o 2 pode ser alterado por administração. Não modificar esse
sysctl para tentar criar o controle do experimento.
[Linux: política de BPF não privilegiado](https://docs.kernel.org/admin-guide/sysctl/kernel.html#unprivileged-bpf-disabled).

## Por que eBPF também pode custar latência

“Sem SDK dentro da aplicação” descreve como a instrumentação é implantada; não
significa ausência de execução no caminho de um evento. Um programa anexado a um
hook executa trabalho quando aquele hook é acionado. O efeito depende do hook,
frequência, operações em mapas/buffers e consumidor em user space. O Agent também
consome CPU e memória. Essa é uma inferência técnica do modelo de execução, não uma
medição de overhead do DogBank. [eBPF: execução orientada a eventos](https://ebpf.io/what-is-ebpf/).

No Datadog, o recorte escolhido aqui é **Universal Service Monitoring**, que usa
`system-probe` e eBPF. Isso não representa todo uso possível de eBPF pela plataforma:
monitoramento de rede e segurança têm finalidades/configurações próprias. O USM
exige ativação e acessos ao host; suporte no kernel não liga esse produto sozinho.
[Datadog: USM](https://www.datadoghq.com/product/universal-service-monitoring/),
[configuração oficial](https://docs.datadoghq.com/universal_service_monitoring/setup/).

Para Java, o outro tratamento usa `-javaagent`, com profiling e métricas de runtime
explicitamente controlados. A documentação lista essas opções separadamente; logo,
“SDK ligado” precisa de uma configuração exata antes de virar uma comparação
reproduzível. [Datadog: Java](https://docs.datadoghq.com/tracing/trace_collection/dd_libraries/java/),
[métricas de runtime](https://docs.datadoghq.com/tracing/metrics/runtime_metrics/?tab=java).

## PUMA/B3, Nasdaq e “Falcon”

A B3 publica interfaces de order entry e documentação de timestamps do PUMA para
analisar mensagens e latências. Essas fontes não estabelecem a configuração de
kernel/eBPF usada nos servidores de produção. Não encontrei evidência pública
primária suficiente para afirmar que o PUMA tenha eBPF de observabilidade ligado,
desligado ou ausente. Ausência dessa evidência não prova ausência de uso.
[B3: EntryPoint](https://www.b3.com.br/en_us/solutions/platforms/puma-trading-system/for-developers-and-vendors/entrypoint-order-entry/),
[B3: PUMA timestamps](https://www.b3.com.br/data/files/9F/05/35/01/B1F8491029BEEC39AC094EA8/B3-PUMA-Timestamps-1.0.4-enUS.pdf).

Interpretei a referência falada a “NASA” como possivelmente Nasdaq. A documentação
oficial de OUCH descreve inclusive uma opção com FPGA para reduzir variabilidade
de filas. Isso evidencia que as arquiteturas podem incluir aceleração dedicada;
não informa se um kernel Linux específico usa eBPF. Não encontrei confirmação
primária suficiente da configuração eBPF interna da Nasdaq.
[Nasdaq: OUCH](https://www.nasdaqtrader.com/Trader.aspx?id=OUCH).

O usuário confirmou que “Falcon” se refere a software de trade. Há produtos de
negociação/market data com esse nome; por exemplo, a Falcon Trading Tech descreve
o FalconMD e sua conectividade B3. Essa página não especifica kernel ou configuração
eBPF, e o fabricante exato do Falcon mencionado ainda não foi estabelecido.
Portanto, não atribuo uma configuração eBPF ao Falcon. O nome do software de trade
não determina a configuração do host que o executa.
[Falcon Trading Tech: FalconMD](https://falcontradingtech.com/pt/marketdata/).

Conclusão aplicável ao estudo: manter o mesmo kernel nos tratamentos, inventariar
programas/attachments e variar a instrumentação deliberadamente. Recompilar um
kernel sem BPF mudaria mais de um fator e responderia outra pergunta.

## Observação nos hosts deste laboratório

A AMI Ubuntu usada no EC2 iniciou programas BPF de políticas de dispositivos/rede
systemd mesmo sem Datadog. Após uma política específica para os hosts descartáveis
e reboot, `bpftool prog show` ficou vazio. Os containers da aplicação usam Podman
sem cgroups; o filtro de dispositivos do container do Agent é removido por um
helper limitado ao seu próprio cgroup. O kernel permanece o mesmo em todos os modos.

No piloto, controle, SDK e métricas assíncronas tiveram inventário vazio; USM carregou
644 programas, com `universal_service_monitoring.state=Running`. A quantidade não
mede overhead nem demonstra, sozinha, quais requisições acionaram cada hook. Os
inventários e o estado do Agent são preservados nos relatórios. Essa observação vale
para esta AMI/configuração e não permite inferir o estado dos sistemas PUMA/Falcon.

Durante a primeira campanha com Exchange Core, `fwupd.service` iniciou via timer e
carregou um programa `sd_devices`. A rodada foi invalidada e a campanha interrompida
pelo gate. A política específica do laboratório foi estendida ao fwupd em ambos os
hosts e um novo ensaio completo iniciado; o relatório da falha permanece salvo. Isso
ilustra por que uma única inspeção no início do dia não comprova controle sem BPF.
