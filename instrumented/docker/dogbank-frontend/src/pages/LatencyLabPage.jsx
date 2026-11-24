import React, { useCallback, useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { Activity, ArrowRight, CheckCircle2, Download, Play, RefreshCw, Server, ShieldCheck, TrendingUp } from 'lucide-react';
import Logo from '../components/common/dogbank-logo';
import ScenarioControls from '../components/lab/ScenarioControls';
import './LatencyLabPage.css';

const modes = {
  control: { title: 'A · Controle fixo', detail: 'DogBank sem Agent, SDK ou BPF carregado. Cliente HTTP local mede e guarda em memória.', color: '#059669' },
  sdk: { title: 'SDK Datadog + Agent', detail: 'Spans Java. Sem USM, profiling, métricas de runtime ou cronômetros do lab.', color: '#7c3aed' },
  ebpf: { title: 'USM/eBPF + Agent', detail: 'Programas USM no Linux. Sem Java agent, fila customizada ou cronômetros do lab.', color: '#0284c7' },
  'async-metrics': { title: 'Métricas assíncronas', detail: 'Uma entrada em fila limitada por execução, exportada em outra thread.', color: '#059669' },
  'internal-timers': { title: 'Diagnóstico: cronômetros', detail: 'Controle com timers internos para estimar seu custo pelo HTTP local.', color: '#475569' },
  agent: { title: 'Agent sozinho', detail: 'Separa o custo básico do coletor.', color: '#d97706' },
  'sdk-runtime': { title: 'SDK + runtime', detail: 'SDK com coleta de métricas de runtime e JMX.', color: '#db2777' },
};
const number = (value, digits = 3) => Number.isFinite(value) ? value.toLocaleString('pt-BR', { maximumFractionDigits: digits, minimumFractionDigits: digits }) : '—';
const stateLabel = { queued: 'Na fila', running: 'Em execução', completed: 'Concluída', completed_with_invalid_rounds: 'Revise as rodadas', failed: 'Interrompida', interrupted: 'Interrompida' };
const api = async (path, body) => {
  const response = await fetch(`/lab-api/${path}`, body ? { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) } : undefined);
  const data = await response.json();
  if (!response.ok) throw new Error(data.error || 'Não foi possível completar a operação.');
  return data;
};

export default function LatencyLabPage() {
  const [state, setState] = useState(null);
  const [error, setError] = useState('');
  const [selected, setSelected] = useState(['control', 'ebpf', 'sdk']);
  const [settings, setSettings] = useState({ workload: 'trade', rate: 50, repetitions: 6, warmup_seconds: 60, duration_seconds: 120, seed: 20261111 });
  const [jobId, setJobId] = useState('');
  const [busy, setBusy] = useState(false);
  const [trade, setTrade] = useState(null);
  const [manualMode, setManualMode] = useState('control');
  const refresh = useCallback(async () => {
    try { setState(await api('state')); } catch (failure) { setError(failure.message); }
  }, []);
  useEffect(() => { refresh(); const timer = setInterval(refresh, 3000); return () => clearInterval(timer); }, [refresh]);
  useEffect(() => { document.title = 'DogBank | Laboratório de latência'; }, []);
  const job = state?.jobs.find((item) => item.id === jobId) || state?.jobs[0];
  const active = Boolean(state?.active) || busy;
  const estimates = Object.entries(job?.analysis || {}).filter(([mode]) => modes[mode]);
  const ranking = estimates.filter(([mode, item]) => ['control', 'ebpf', 'sdk'].includes(mode) && Number.isFinite(item.mean_ms)).sort((a, b) => a[1].mean_ms - b[1].mean_ms);
  const planned = selected.length * settings.repetitions;
  const minutes = Math.ceil(planned * (settings.warmup_seconds + settings.duration_seconds + 20) / 60);

  const act = async (operation) => {
    setBusy(true); setError('');
    try { await operation(); await refresh(); } catch (failure) { setError(failure.message); }
    finally { setBusy(false); }
  };
  const start = () => act(async () => { const created = await api('jobs', { ...settings, modes: selected }); setJobId(created.id); });
  const toggle = (mode) => {
    if (mode === 'control') return;
    setSelected((current) => current.includes(mode) ? current.filter((value) => value !== mode) : [...current, mode]);
  };

  return (
    <div className="latency-lab min-h-screen bg-slate-50 text-slate-900">
      <header className="border-b border-slate-200 bg-white">
        <div className="max-w-7xl mx-auto px-6 py-5 flex flex-wrap items-center justify-between gap-3">
          <div className="flex items-center gap-5"><Logo /><span className="border-l border-slate-200 pl-5 text-sm text-slate-500"><Link to="/broker" className="text-violet-600">Broker</Link> <span className="mx-2">/</span> Laboratório</span></div>
          <span className="inline-flex items-center gap-2 rounded-full bg-violet-50 text-violet-700 px-3 py-1.5 text-xs font-semibold"><span className={`w-2 h-2 rounded-full ${active ? 'bg-amber-500 animate-pulse' : 'bg-emerald-500'}`} />{active ? 'Experimento em andamento' : 'Ambiente de demonstração'}</span>
        </div>
      </header>
      <main className="max-w-7xl mx-auto px-6 py-4 space-y-3">
        <div className="lab-compact-heading"><h1>Laboratório de latência</h1><span>Duas EC2 · A controle fixo · B SDK/USM · um HTTP por trade</span></div>
        <ScenarioControls state={state} busy={busy} onSwitch={(mode) => act(() => api('mode', { mode }))} />
        {error && <div role="alert" className="rounded-2xl border border-red-200 bg-red-50 text-red-800 p-4 text-sm">{error}</div>}
        <details className="lab-configuration"><summary>Configurar e iniciar campanha <span>{selected.length} cenários · {planned} rodadas · ~{minutes} min · execução sequencial</span></summary><div className="grid lg:grid-cols-3 gap-6">
          <section className="lg:col-span-2 bg-white rounded-2xl border border-slate-200 p-6">
            <div className="flex items-center gap-2 mb-1"><Activity size={20} className="text-violet-600" /><h2 className="text-lg font-bold">Cenários do experimento</h2></div>
            <p className="text-sm text-slate-500 mb-5">A executa o controle. B alterna USM/eBPF e SDK. Cada rodada usa o mesmo DogBank e motor de trade. Os demais cenários são diagnósticos opcionais.</p>
            <div className="grid sm:grid-cols-2 gap-3">{Object.entries(modes).map(([key, item]) => (
              <label key={key} className={`rounded-xl border p-4 flex items-start gap-3 cursor-pointer transition ${selected.includes(key) ? 'border-violet-300 bg-violet-50/50' : 'border-slate-200'}`}>
                <input type="checkbox" aria-label={item.title} checked={selected.includes(key)} disabled={active || key === 'control'} onChange={() => toggle(key)} className="mt-1 accent-violet-600" />
                <span><span className="font-semibold text-sm block">{item.title}</span><span className="text-xs text-slate-500 block mt-1 leading-relaxed">{item.detail}</span></span>
              </label>
            ))}</div>
          </section>
          <section className="bg-white rounded-2xl border border-slate-200 p-6">
            <h2 className="text-lg font-bold mb-4">Desenho da campanha</h2>
            <label className="block text-xs font-semibold text-slate-600 mb-4">Fluxo testado<select aria-label="Fluxo testado" disabled={active} value={settings.workload} onChange={(event) => setSettings({ ...settings, workload: event.target.value })} className="w-full mt-2 rounded-lg border border-slate-200 p-2.5 text-sm text-slate-900"><option value="trade">Trade (Exchange Core)</option><option value="investment">Investimento CDI (HTTP + banco)</option></select></label>
            <div className="grid grid-cols-2 gap-4">{[
              ['rate', 'Operações / segundo', 1, 500], ['repetitions', 'Blocos', 1, 30],
              ['warmup_seconds', 'Aquecimento (s)', 5, 300], ['duration_seconds', 'Medição (s)', 5, 600],
            ].map(([key, title, min, max]) => <label key={key} className="text-xs font-semibold text-slate-600">{title}<input type="number" min={min} max={max} disabled={active} value={settings[key]} onChange={(event) => setSettings({ ...settings, [key]: Number(event.target.value) })} className="w-full mt-2 rounded-lg border border-slate-200 p-2.5 text-sm text-slate-900" /></label>)}</div>
            <p className="text-xs text-slate-500 mt-4 leading-relaxed">{planned} rodadas · cerca de {minutes} min, incluindo a troca de cenário. O banco é recriado antes de cada rodada.</p>
            <button onClick={start} disabled={active || !state} className="w-full mt-5 rounded-xl bg-violet-600 text-white py-3 text-sm font-semibold flex items-center justify-center gap-2 disabled:opacity-40 hover:bg-violet-700"><Play size={16} /> Iniciar campanha</button>
            <p className="text-xs text-slate-500 mt-3">Com os três cenários principais, 6 blocos completam o ciclo de posições. Isso equilibra a ordem; não garante poder estatístico.</p>
          </section>
        </div></details>
        <section className="bg-white rounded-2xl border border-slate-200 p-6">
          <div className="flex flex-wrap items-center justify-between gap-4 mb-5">
            <div><h2 className="text-lg font-bold">Resultados da campanha</h2><p className="text-sm text-slate-500 mt-1">{job ? `${stateLabel[job.status] || job.status} · ${job.rounds.length}/${job.planned_rounds} rodadas` : 'Inicie uma campanha para comparar os cenários.'}</p></div>
            <div className="flex items-center gap-3">{state?.jobs.length > 0 && <select aria-label="Campanha" value={job?.id || ''} onChange={(event) => setJobId(event.target.value)} className="rounded-lg border border-slate-200 p-2 text-xs max-w-48">{state.jobs.map((item) => <option key={item.id} value={item.id}>{new Date(item.created_at).toLocaleString('pt-BR')}</option>)}</select>}
              {job && <a href={`/lab-api/results/${job.id}/summary.json`} className="inline-flex items-center gap-2 text-xs font-semibold text-violet-700"><Download size={15} /> Relatório JSON</a>}
            </div>
          </div>
          {job && <p className="text-xs text-slate-500 mb-4">Configuração desta campanha: {job.workload === 'trade' ? (job.engine?.name === 'exchange-core' ? 'trade Exchange Core' : 'trade mock legado') : 'investimento CDI'} · {job.rate} operações/s · {job.repetitions} repetição(ões) · aquecimento de {job.warmup_seconds} s · medição de {job.duration_seconds} s por rodada.</p>}
          {job?.status === 'running' && <div className="rounded-xl bg-slate-50 p-3 text-sm flex items-center gap-2 mb-3"><RefreshCw size={15} className="animate-spin text-violet-600" />{job.progress}</div>}
          {job?.error && <div role="alert" className="rounded-xl bg-red-50 text-red-800 p-4 text-sm mb-5">{job.error}</div>}
          {estimates.length ? <>
            <div className="lab-ranking-heading"><strong>Ranking de latência observada</strong><span>Menor média HTTP primeiro</span></div>
            <div className="lab-ranking">{ranking.map(([mode, item], index) => <div className="lab-rank-card" key={mode} style={{ '--scenario-color': modes[mode].color }}><span className="lab-rank-position">{index + 1}º</span><div><span className="lab-rank-name">{modes[mode].title}</span><strong>{number(item.mean_ms)} <small>ms</small></strong><span className="lab-rank-detail">{mode === 'control' ? 'Referência · EC2 A' : `${number(item.delta_percent, 1)}% vs controle · EC2 B`}</span></div></div>)}</div>
            <div className="overflow-x-auto"><table className="w-full text-sm text-left"><thead className="text-xs text-slate-500 border-b border-slate-200"><tr>{['Cenário', 'Média HTTP', 'p95 HTTP', 'p99 HTTP', 'Trades medidos', 'Δ vs controle'].map((title) => <th key={title} className="py-3 pr-4 font-semibold whitespace-nowrap">{title}</th>)}</tr></thead><tbody>{estimates.map(([mode, item]) => <tr key={mode} className="border-b border-slate-100"><td className="py-4 pr-4 font-semibold whitespace-nowrap">{modes[mode].title}</td><td className="pr-4">{number(item.mean_ms)} ms</td><td className="pr-4">{number(item.p95_ms)} ms</td><td className="pr-4">{number(item.p99_ms)} ms</td><td className="pr-4">{number(item.requests, 0)}</td><td className="pr-4 whitespace-nowrap">{mode === 'control' ? 'Referência' : (Number.isFinite(item.delta_mean_ms) ? `${number(item.delta_mean_ms)} ms` : '—')}</td></tr>)}</tbody></table></div>
            <p className="text-xs text-slate-500 mt-3">Aquecimento excluído. Ranking descritivo: a diferença inclui as duas EC2 e não isola o custo da instrumentação.</p>
            {state?.dashboard_url && <a className="lab-timeline-link" href={state.dashboard_url} target="_blank" rel="noreferrer"><Activity size={15} /> Ver séries temporais e contagem de trades no Datadog <ArrowRight size={15} /></a>}
          </> : <div className="rounded-xl border border-dashed border-slate-200 py-12 text-center text-slate-400"><TrendingUp className="mx-auto mb-3" size={30} /><p className="text-sm">A distribuição aparecerá após a primeira rodada válida.</p></div>}
          {job?.protocol === 'dual-host-local-http-v3' && <p className="text-sm text-amber-800 mt-3">Medição: cliente HTTP local → memória → envio dos resultados após a rodada. USM/SDK coletam durante seus respectivos cenários.</p>}
          {estimates.some(([, item]) => item.versus_agent) && <p className="text-xs text-slate-600 mt-3">Incremento com Agent presente: {estimates.filter(([, item]) => item.versus_agent).map(([mode, item]) => `${modes[mode].title}: ${number(item.versus_agent.delta_mean_ms * 1000, 1)} µs`).join(' · ')}. Estimativas exploratórias; não pressupõem efeitos aditivos.</p>}
          {job?.rounds.length > 0 && <details className="mt-6"><summary className="text-sm font-semibold text-slate-700 cursor-pointer">Rodadas e dados por requisição</summary><div className="mt-3 divide-y divide-slate-100">{job.rounds.map((row) => <div key={row.id} className="py-3 flex flex-wrap items-center justify-between gap-3 text-xs"><span className={row.valid ? 'text-emerald-700' : 'text-red-700'}>{row.valid ? '✓ Verificações técnicas OK' : '✕ Inválida'} · bloco {row.block} · {modes[row.mode]?.title || row.mode} · {row.requests} requisições</span><span className="text-slate-500">{number(row.mean_ms)} ms · {row.invalid_reasons.join('; ')}</span><a href={`/lab-api/results/${job.id}/${row.csv}`} className="text-violet-700 font-semibold">CSV por requisição</a>{row.raw && <a href={`/lab-api/results/${job.id}/${row.raw}`} className="text-violet-700 font-semibold">Bruto + aquecimento</a>}</div>)}</div></details>}
          {job?.limitations?.some((item) => item.startsWith('Short pilot')) && <p className="mt-4 text-xs text-amber-700">Campanha curta de validação. Amplie aquecimento, duração e repetições antes de tirar uma conclusão de overhead.</p>}
        </section>
        <details className="lab-configuration"><summary>Investimento manual e detalhes do ambiente</summary><div className="grid lg:grid-cols-2 gap-6">
          <section className="bg-white rounded-2xl border border-slate-200 p-6"><h2 className="text-lg font-bold flex items-center gap-2"><ArrowRight size={19} className="text-violet-600" /> Experimentar um investimento</h2><p className="text-sm text-slate-500 mt-2">Aporte sintético de R$ 100 em CDI. A operação manual inclui conexão HTTP e fica fora da campanha.</p><div className="flex gap-2 mt-4"><select aria-label="Cenário manual" disabled={active} value={manualMode} onChange={(event) => setManualMode(event.target.value)} className="flex-1 rounded-lg border border-slate-200 p-2 text-sm">{Object.entries(modes).map(([key, item]) => <option key={key} value={key}>{item.title}</option>)}</select><button disabled={active} onClick={() => act(() => api('mode', { mode: manualMode }))} className="rounded-lg border border-slate-200 px-4 text-sm font-semibold disabled:opacity-40">Ativar</button></div><button disabled={active} onClick={() => act(async () => setTrade(await api('trade', {})))} className="mt-3 w-full rounded-xl bg-slate-900 text-white py-3 text-sm font-semibold disabled:opacity-40">Aplicar R$ 100</button><p className="text-xs text-slate-500 mt-3">Cenário ativo: {modes[state?.active_mode]?.title || 'Verificando'}</p>{trade && <div className="mt-4 p-3 rounded-xl bg-emerald-50 text-emerald-800 text-sm"><CheckCircle2 className="inline mr-2" size={16} />{trade.position.positionId} · {number(trade.latency_ms)} ms</div>}</section>
          <section className="bg-white rounded-2xl border border-slate-200 p-6"><h2 className="text-lg font-bold flex items-center gap-2"><Server size={19} className="text-violet-600" /> Ambiente do estudo</h2><div className="text-sm text-slate-500 mt-4 space-y-3"><p>{state?.infrastructure?.instance_type || '—'} · Spot · {state?.infrastructure?.az || '—'}</p><p>Kernel: {state?.infrastructure?.kernel || '—'}</p><p className="flex items-start gap-2"><ShieldCheck size={17} className="text-emerald-600 shrink-0" />Cada rodada verifica BPF, processos do Agent, SDK e cronômetros antes/depois. Uma configuração divergente interrompe a medição.</p><p>team: mid-market · region: Latam<br />engineer: Pedro Schawirin</p><p className="text-xs">Resultados se aplicam a este workload e a esta infraestrutura. Os detalhes de configuração e os inventários estão no relatório.</p></div></section>
        </div></details>
        <footer className="text-xs text-slate-400 pb-4">DogBank · Laboratório de trades e investimentos · Dados sintéticos</footer>
      </main>
    </div>
  );
}
