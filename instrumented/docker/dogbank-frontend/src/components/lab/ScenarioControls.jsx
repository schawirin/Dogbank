import React, { useState } from 'react';
import { ArrowRightLeft, ExternalLink, Loader2, ShieldCheck } from 'lucide-react';
import './ScenarioControls.css';

const modes = {
  control: 'A · Controle fixo',
  sdk: 'Datadog SDK + Agent',
  ebpf: 'Datadog USM/eBPF + Agent',
  'async-metrics': 'Métricas assíncronas · SDK/eBPF off',
  agent: 'Diagnóstico: Agent sozinho',
  'internal-timers': 'Diagnóstico: cronômetros internos',
  'sdk-runtime': 'Diagnóstico: SDK + runtime',
};
const names = { control: 'A · Controle', sdk: 'SDK Java', ebpf: 'eBPF / USM', 'async-metrics': 'Métricas async', agent: 'Agent sozinho', 'internal-timers': 'Cronômetros internos', 'sdk-runtime': 'SDK + runtime' };

export default function ScenarioControls({ state, busy, onSwitch }) {
  const [selection, setSelection] = useState('');
  const mode = state?.backend_mode || state?.active_mode;
  const target = selection || (modes[mode] ? mode : 'control');
  const observed = state?.scenario;
  const switching = Boolean(state?.switching_to);
  const active = Boolean(state?.benchmark_active || state?.active);
  const disabled = !state || busy || active;
  const ready = Boolean(observed && observed.mode === mode && !active);
  return <section className="scenario-bar" aria-label="Cenário de observabilidade">
    <div className="scenario-picker">
      <label htmlFor="observability-scenario"><ArrowRightLeft size={14} /> Cenário do backend</label>
      <select id="observability-scenario" value={target} disabled={disabled} onChange={(event) => setSelection(event.target.value)}>
        {Object.entries(modes).map(([key, label]) => <option key={key} value={key}>{label}</option>)}
      </select>
      <button disabled={disabled || (target === mode && ready)} onClick={() => onSwitch(target)}>
        {switching || busy ? <Loader2 size={13} className="animate-spin" /> : <ArrowRightLeft size={13} />}{switching ? 'Ativando…' : 'Ativar'}
      </button>
    </div>
    <div className="scenario-observed" aria-live="polite">
      <span title={observed ? `Última validação: ${new Date(observed.verified_at * 1000).toLocaleTimeString('pt-BR')}` : 'Aguardando validação'} className={`scenario-status ${ready ? 'is-ready' : ''}`}><ShieldCheck size={13} />{switching ? `Ativando ${names[state.switching_to]}…` : active ? 'Campanha em execução' : ready ? `Ativo: ${names[mode]}` : 'Cenário não validado'}</span>
      <span>Agent <b>{observed ? (observed.agent_running ? 'ON' : 'OFF') : '—'}</b></span>
      <span>SDK <b>{observed ? (observed.java_agent_loaded ? 'ON' : 'OFF') : '—'}</b></span>
      <span>eBPF <b>{observed ? (observed.bpf_programs ? `ON · ${observed.bpf_programs}` : 'OFF · 0') : '—'}</b></span>
      <span>Timers <b>{observed ? (observed.internal_timings_enabled ? 'ON' : 'OFF') : '—'}</b></span>
      <span>Métricas async <b>{observed ? (observed.async_metrics_enabled ? 'ON' : 'OFF') : '—'}</b></span>
      {state?.pilot_dashboard_url && <a href={state.pilot_dashboard_url} target="_blank" rel="noreferrer">Resultado do piloto <ExternalLink size={11} /></a>}
      <a href={state?.dashboard_url || "https://app.datadoghq.com/apm/traces?query=service%3Adogbank-latency-investment%20env%3Alatency-lab"} target="_blank" rel="noreferrer">{state?.dashboard_url ? 'Campanha no Datadog' : 'Datadog'} <ExternalLink size={11} /></a>
    </div>
    <p>A: controle sem instrumentação. B: USM/eBPF ou SDK. Cada EC2 tem DogBank + Exchange Core e cliente HTTP local. Trocar o cenário reinicia o backend selecionado.</p>
  </section>;
}
