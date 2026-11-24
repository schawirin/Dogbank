import React, { useCallback, useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { ArrowDownLeft, ArrowUpRight, Bot, Download, FlaskConical, Pause, Play, Plus, Search, TrendingUp, Wallet, X } from 'lucide-react';
import Logo from '../components/common/dogbank-logo';
import ScenarioControls from '../components/lab/ScenarioControls';
import './BrokerPage.css';

const usd = (value, currency = 'USD') => Number(value || 0).toLocaleString('pt-BR', { style: 'currency', currency });
const decimal = (value, digits = 2) => Number.isFinite(value) ? value.toLocaleString('pt-BR', { minimumFractionDigits: digits, maximumFractionDigits: digits }) : '—';
const clock = (value) => value ? new Date(value * 1000).toLocaleTimeString('pt-BR') : '—';
const modeName = { control: 'Controle', sdk: 'SDK', ebpf: 'eBPF', 'async-metrics': 'Métricas async', agent: 'Agent', 'sdk-runtime': 'SDK + runtime' };
const sourceName = (quote) => quote?.source === 'synthetic' ? 'Preço sintético' : quote?.stale ? 'Cache Yahoo' : 'Yahoo Finance';
const call = async (path, body) => {
  const response = await fetch(`/broker-api/${path}`, body ? { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) } : undefined);
  const result = await response.json();
  if (!response.ok) throw new Error(result.error || 'Não foi possível completar a operação.');
  return result;
};

function PriceChart({ quote }) {
  const [hover, setHover] = useState(null);
  useEffect(() => setHover(null), [quote?.symbol]);
  const history = quote?.history || [];
  if (history.length < 2) return <div className="broker-empty-chart">Série intradiária indisponível.</div>;
  const minimum = Math.min(...history.map((item) => item.price));
  const maximum = Math.max(...history.map((item) => item.price));
  const range = maximum - minimum || 1;
  const point = (item, index) => [12 + index / (history.length - 1) * 616, 204 - (item.price - minimum) / range * 170];
  const points = history.map((item, index) => point(item, index).join(',')).join(' ');
  const color = quote.change_percent >= 0 ? '#059669' : '#e11d48';
  const active = hover === null ? null : history[hover];
  const position = active ? point(active, hover) : null;
  return <div className="broker-chart">
    {active && <div className="absolute top-0 right-0 bg-slate-900 text-white rounded-lg px-3 py-1.5 text-xs z-10">{clock(active.time)} · {usd(active.price, quote.currency)}</div>}
    <svg viewBox="0 0 640 230" preserveAspectRatio="none" className="broker-chart-svg" role="img" aria-label={`Histórico de referência de ${quote.symbol}`} onMouseLeave={() => setHover(null)} onMouseMove={(event) => { const box = event.currentTarget.getBoundingClientRect(); setHover(Math.min(history.length - 1, Math.max(0, Math.round((event.clientX - box.left) / box.width * (history.length - 1))))); }}>
      <defs><linearGradient id="broker-price-fill" x1="0" y1="0" x2="0" y2="1"><stop offset="0%" stopColor={color} stopOpacity=".17" /><stop offset="100%" stopColor={color} stopOpacity="0" /></linearGradient></defs>
      {[35, 90, 145, 204].map((y) => <line key={y} x1="12" x2="628" y1={y} y2={y} stroke="#f1f5f9" strokeDasharray="4 4" />)}
      <polygon points={`12,218 ${points} 628,218`} fill="url(#broker-price-fill)" />
      <polyline points={points} stroke={color} strokeWidth="2.5" fill="none" strokeLinejoin="round" strokeLinecap="round" />
      {position && <><line x1={position[0]} x2={position[0]} y1="25" y2="218" stroke="#94a3b8" strokeDasharray="3 3" /><circle cx={position[0]} cy={position[1]} r="4" fill={color} stroke="white" strokeWidth="2" /></>}
    </svg>
    <div className="flex justify-between text-xs text-slate-400"><span>{clock(history[0].time)}</span><span>{sourceName(quote)} · {quote.source === 'synthetic' ? 'série simulada' : 'série de referência'}</span><span>{clock(history[history.length - 1].time)}</span></div>
  </div>;
}

export default function BrokerPage() {
  const [data, setData] = useState(null);
  const [symbol, setSymbol] = useState('DDOG');
  const [quantity, setQuantity] = useState(1);
  const [side, setSide] = useState('BUY');
  const [ticker, setTicker] = useState('');
  const [search, setSearch] = useState('');
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [busy, setBusy] = useState(false);
  const [robot, setRobot] = useState({ interval_seconds: 5, max_orders: 50, quantity: 1, symbols: ['DDOG', 'NVDA', 'MSFT'] });
  const [orderTab, setOrderTab] = useState('manual');
  const [ledgerTab, setLedgerTab] = useState('orders');
  const [comparisonOpen, setComparisonOpen] = useState(false);
  const [comparison, setComparison] = useState({ repetitions: 6, rate: 50, warmup_seconds: 60, duration_seconds: 120 });
  const comparisonDialog = useRef(null);
  useEffect(() => {
    if (comparisonOpen && !comparisonDialog.current.open) comparisonDialog.current.showModal();
    if (!comparisonOpen && comparisonDialog.current.open) comparisonDialog.current.close();
  }, [comparisonOpen]);
  const initialized = useRef(false);
  const refresh = useCallback(async () => {
    try {
      const next = await call('state'); setData(next);
      if (!initialized.current) { setRobot(next.robot); initialized.current = true; }
    } catch (failure) { setError(failure.message); }
  }, []);
  useEffect(() => { document.title = 'DogBank | Broker de simulação'; refresh(); const timer = setInterval(refresh, 2500); return () => clearInterval(timer); }, [refresh]);
  const quote = data?.quotes.find((item) => item.symbol === symbol) || data?.quotes[0];
  const locked = !data || busy || data?.benchmark_active || data?.backend_mode === 'unknown';
  const action = async (callback) => {
    setBusy(true); setError(''); setNotice('');
    try { await callback(); await refresh(); } catch (failure) { setError(failure.message); }
    finally { setBusy(false); }
  };
  const sendOrder = () => action(async () => { const response = await call('order', { symbol: quote.symbol, side, quantity: Number(quantity) }); setNotice(`${side === 'BUY' ? 'Compra' : 'Venda'} simulada: ${quantity} ${quote.symbol} · ${decimal(response.order.latency_ms)} ms no backend.`); });
  const toggleRobotSymbol = (value) => setRobot((current) => ({ ...current, symbols: current.symbols.includes(value) ? current.symbols.filter((item) => item !== value) : [...current.symbols, value] }));

  const switchMode = (mode) => action(async () => {
    const response = await fetch('/lab-api/mode', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ mode }) });
    const result = await response.json();
    if (!response.ok) throw new Error(result.error || 'Não foi possível ativar o cenário.');
    setNotice(`${modeName[result.mode]} ativo. SDK ${result.scenario.java_agent_loaded ? 'ON' : 'OFF'} · ${result.bpf_programs} programas BPF.`);
  });

  const startComparison = () => action(async () => {
    const response = await fetch('/lab-api/jobs', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ ...comparison, modes: ['control', 'sdk', 'ebpf'], workload: 'trade', seed: 20261111, execution_strategy: 'sequential' }) });
    const result = await response.json();
    if (!response.ok) throw new Error(result.error || 'Não foi possível iniciar a comparação.');
    setComparisonOpen(false);
    setNotice(`Comparação ${result.id} iniciada. Acompanhe o andamento aqui e os resultados em Comparar cenários.`);
  });

  return <div className="broker-app">
    <header className="broker-header"><div className="broker-brand"><Logo /><nav><span>Broker</span><Link to="/latency-lab"><FlaskConical size={14} /> Comparar cenários</Link></nav></div><span className="broker-paper-label">Paper trading · saldo virtual</span></header>
    <div className="broker-tape-window" aria-label="Faixa de cotações"><div className="broker-tape">{[0, 1].map((copy) => <div key={copy} className="broker-tape-copy" aria-hidden={copy === 1}>{data?.quotes.map((item) => <div key={item.symbol} className="broker-tape-item"><b>{item.symbol}</b><span>{usd(item.price, item.currency || 'USD')}</span><span className={item.change_percent >= 0 ? 'text-emerald-400' : 'text-rose-400'}>{item.change_percent >= 0 ? '+' : ''}{decimal(item.change_percent)}%</span>{item.source === 'synthetic' && <small>SIM</small>}</div>)}</div>)}</div></div>
    <main className="broker-main">
      <div className="broker-heading"><h1>Mesa de simulação</h1><p>{data?.scenario?.engine?.name === 'exchange-core' ? `Exchange Core ${data.scenario.engine.version} · venue simulada` : 'Validando motor de execução…'}</p><button className="broker-compare-button" disabled={!data || busy || data?.benchmark_active} onClick={() => { setError(''); setComparisonOpen(true); }}><FlaskConical size={13} /> Comparar os três</button></div>
      <ScenarioControls state={data} busy={busy} onSwitch={switchMode} />
      {(error || notice || data?.benchmark_active) && <div role={error ? 'alert' : 'status'} className={`broker-message ${error ? 'is-error' : ''}`}>
        {error || (data?.activity === 'switching' ? `Ativando ${modeName[data.switching_to]}: aguarde a validação do backend. Ordens pausadas.` : data?.benchmark_active ? `${data?.campaign?.progress || 'Campanha ativa'}. Robô, ordens e cotações pausados.` : notice)}
        {!data?.benchmark_active && <button aria-label="Fechar aviso" onClick={() => { setError(''); setNotice(''); }}><X size={13} /></button>}
      </div>}
      <section className="broker-metrics">{[
        ['Patrimônio virtual', data ? usd(data.equity) : '—', <Wallet size={15} />, 'Saldo + posições'],
        ['Disponível', data ? usd(data.cash) : '—', <ArrowDownLeft size={15} />, 'Carteira inicial: US$ 100.000'],
        ['Resultado', data ? usd(data.total_return) : '—', <TrendingUp size={15} />, `Realizado ${usd(data?.realized_pnl)}`],
        ['Ordens executadas', data?.order_count ?? '—', <ArrowUpRight size={15} />, `HTTP Exchange Core: ${decimal(data?.mean_latency_ms)} ms em média`],
      ].map(([label, value, icon, detail]) => <div key={label}><span>{icon}{label}</span><strong className={label === 'Resultado' ? (data?.total_return >= 0 ? 'text-emerald-600' : 'text-rose-600') : ''}>{value}</strong><small>{detail}</small></div>)}</section>
      <div className="broker-workspace">
        <aside className="broker-panel broker-watchlist"><div className="broker-panel-heading"><h2>Minha lista</h2><small>{data?.watchlist.length || 0}/15</small></div>
          <div className="broker-search"><Search size={13} /><input aria-label="Buscar ticker" value={search} onChange={(event) => setSearch(event.target.value)} placeholder="Buscar ticker" /></div>
          <div className="broker-watchlist-items">{data?.quotes.filter((item) => `${item.symbol} ${item.name}`.toLowerCase().includes(search.toLowerCase())).map((item) => <div key={item.symbol} className={`broker-watchlist-row ${quote?.symbol === item.symbol ? 'is-selected' : ''}`}><button onClick={() => setSymbol(item.symbol)}><span><b>{item.symbol}</b><small>{item.name}</small></span><span><b>{usd(item.price, item.currency || 'USD')}</b><small className={item.change_percent >= 0 ? 'text-emerald-600' : 'text-rose-500'}>{item.change_percent >= 0 ? '+' : ''}{decimal(item.change_percent)}%</small></span></button><button aria-label={`Remover ${item.symbol}`} disabled={locked} onClick={() => action(() => call('watchlist', { symbol: item.symbol, action: 'remove' }))} className="broker-remove"><X size={11} /></button></div>)}</div>
          <form onSubmit={(event) => { event.preventDefault(); action(async () => { await call('watchlist', { symbol: ticker }); setTicker(''); }); }} className="broker-add-ticker"><input aria-label="Novo ticker" placeholder="Adicionar ticker…" value={ticker} onChange={(event) => setTicker(event.target.value.toUpperCase())} disabled={locked} /><button aria-label="Salvar ticker" disabled={locked || !ticker}><Plus size={14} /></button></form>
        </aside>
        <div className="broker-center">
          <section className="broker-panel broker-market"><div className="broker-market-heading"><div><b>{quote?.symbol || '—'}</b><span>{quote?.name}</span></div><small>{!quote ? 'Carregando' : quote.source === 'synthetic' ? 'Simulado' : quote.market_open ? 'Pregão aberto' : 'Pregão encerrado'}</small></div>
            <div className="broker-market-price"><strong>{quote ? usd(quote.price, quote.currency || 'USD') : '—'}</strong><span className={quote?.change_percent >= 0 ? 'text-emerald-600' : 'text-rose-600'}>{quote?.change_percent >= 0 ? '+' : ''}{decimal(quote?.change_percent)}%</span></div>
            <PriceChart quote={quote} /><div className="broker-market-source"><span>{quote ? `${sourceName(quote)} · ${clock(quote.asof)}` : 'Buscando referência…'}</span>{quote?.url && <a href={quote.url} target="_blank" rel="noreferrer">Yahoo ↗</a>}</div>
          </section>
          <section className="broker-panel broker-ledger"><div className="broker-panel-heading"><div className="broker-tabs" role="tablist" aria-label="Carteira e execuções"><button role="tab" aria-selected={ledgerTab === 'orders'} onClick={() => setLedgerTab('orders')}>Execuções <small>{data?.order_count || 0}</small></button><button role="tab" aria-selected={ledgerTab === 'positions'} onClick={() => setLedgerTab('positions')}>Posições <small>{data?.positions.length || 0}</small></button></div><a href="/broker-api/orders.csv" className="broker-export"><Download size={12} /> CSV</a></div>
            <div className="broker-table-scroll" role="tabpanel" aria-label={ledgerTab === 'orders' ? 'Execuções' : 'Posições'}>
              {ledgerTab === 'orders' ? <><table><thead><tr>{['Hora', 'Ativo', 'Ordem', 'Qtd.', 'Preço', 'Cenário', 'HTTP'].map((value) => <th key={value}>{value}</th>)}</tr></thead><tbody>{data?.orders.map((item) => <tr key={item.id}><td>{new Date(item.executed_at).toLocaleTimeString('pt-BR')}</td><td><b>{item.symbol}</b></td><td><span className={item.side === 'BUY' ? 'text-emerald-600' : 'text-rose-600'}>{item.side === 'BUY' ? 'Compra' : 'Venda'}</span><small className="broker-order-origin">{item.origin === 'robot' ? 'Robô' : 'Manual'}</small></td><td>{item.quantity}</td><td>{usd(item.price)}</td><td>{modeName[item.mode] || item.mode}<small className="broker-order-origin">{item.engine === 'exchange-core' ? `Exchange Core ${item.engine_version}` : 'Mock legado'}</small></td><td>{decimal(item.latency_ms)} ms</td></tr>)}</tbody></table>{!data?.orders.length && <p className="broker-empty">Suas execuções fictícias aparecerão aqui.</p>}</> : <><table><thead><tr>{['Ativo', 'Qtd.', 'Preço médio', 'Valor atual', 'Resultado'].map((value) => <th key={value}>{value}</th>)}</tr></thead><tbody>{data?.positions.map((item) => <tr key={item.symbol}><td><b>{item.symbol}</b></td><td>{item.quantity}</td><td>{usd(item.average_price)}</td><td>{usd(item.market_value)}</td><td className={item.unrealized_pnl >= 0 ? 'text-emerald-600' : 'text-rose-600'}>{usd(item.unrealized_pnl)}</td></tr>)}</tbody></table>{!data?.positions.length && <p className="broker-empty">Sua primeira compra aparecerá aqui.</p>}</>}
            </div>
          </section>
        </div>
        <aside className="broker-panel broker-execution"><div className="broker-panel-heading"><div className="broker-tabs" role="tablist" aria-label="Tipo de execução"><button role="tab" aria-selected={orderTab === 'manual'} onClick={() => setOrderTab('manual')}>Nova ordem</button><button role="tab" aria-selected={orderTab === 'robot'} onClick={() => setOrderTab('robot')}><Bot size={13} /> Robô <i className={data?.robot.enabled ? 'is-running' : ''} /></button></div></div>
          <div className="broker-execution-body" role="tabpanel" aria-label={orderTab === 'manual' ? 'Nova ordem' : 'Robô broker'}>
            {orderTab === 'manual' ? <>
              <div className="broker-order-symbol"><b>{quote?.symbol || '—'}</b><span>{quote?.name}</span></div>
              <div className="broker-side">{['BUY', 'SELL'].map((value) => <button key={value} disabled={locked} onClick={() => setSide(value)} className={side === value ? `is-selected ${value.toLowerCase()}` : ''}>{value === 'BUY' ? 'Comprar' : 'Vender'}</button>)}</div>
              <label className="broker-field">Quantidade de ações<input aria-label="Quantidade da ordem" type="number" min="1" max="10000" step="1" value={quantity} disabled={locked} onChange={(event) => setQuantity(Number(event.target.value))} /></label>
              <div className="broker-quantities">{[1, 5, 10].map((value) => <button key={value} disabled={locked} onClick={() => setQuantity(value)}>{value}</button>)}</div>
              <div className="broker-order-total"><span>Total de referência</span><b>{usd((quote?.price || 0) * quantity, quote?.currency || 'USD')}</b></div>
              <button disabled={locked || !quote || quote.currency !== 'USD'} onClick={sendOrder} className={`broker-primary ${side === 'SELL' ? 'is-sell' : 'is-buy'}`}>{side === 'BUY' ? 'Simular compra' : 'Simular venda'}</button>
              <p className="broker-hint">{quote && quote.currency !== 'USD' ? 'Esta carteira opera ativos cotados em USD.' : 'Matching no Exchange Core com contraparte e fundos virtuais. Nenhuma ordem é enviada ao mercado.'}</p>
            </> : <>
              <p className="broker-hint">Compra/venda alternadas, em rodízio pelos ativos selecionados.</p>
              <div className="broker-robot-symbols">{data?.watchlist.map((item) => <button key={item} disabled={locked || data?.robot.enabled} onClick={() => toggleRobotSymbol(item)} className={robot.symbols.includes(item) ? 'is-selected' : ''}>{item}</button>)}</div>
              <div className="broker-robot-fields">{[['interval_seconds', 'Intervalo (s)', 2, 60], ['max_orders', 'Limite de ordens', 1, 500], ['quantity', 'Ações por ordem', 1, 100]].map(([key, label, min, max]) => <label key={key} className="broker-field">{label}<input aria-label={label} type="number" min={min} max={max} disabled={locked || data?.robot.enabled} value={robot[key]} onChange={(event) => setRobot({ ...robot, [key]: Number(event.target.value) })} /></label>)}</div>
              <button disabled={locked} onClick={() => action(() => call('robot', { ...robot, enabled: !data?.robot.enabled }))} className="broker-primary">{data?.robot.enabled ? <Pause size={14} /> : <Play size={14} />}{data?.robot.enabled ? 'Pausar robô' : 'Iniciar robô'}</button>
              <p className="broker-hint">{data?.robot.paused_by_benchmark ? 'Pausado pelo benchmark' : `${data?.robot.executed || 0} de ${data?.robot.max_orders || robot.max_orders} ordens na sessão`}</p>{data?.robot_error && <p className="broker-hint text-rose-600">{data.robot_error}</p>}
            </>}
          </div>
          <div className="broker-feed-controls"><span>Fonte de preços · atualização 60 s</span><div><button disabled={locked} onClick={() => action(() => call('source', { mode: 'auto' }))} className={data?.source_mode === 'auto' ? 'is-selected' : ''}>Yahoo + cache</button><button disabled={locked} onClick={() => action(() => call('source', { mode: 'synthetic' }))} className={data?.source_mode === 'synthetic' ? 'is-selected' : ''}>Sintético</button></div>{data?.feed_error && <p title={data.feed_error}>Referência indisponível: cache ou preço sintético identificado.</p>}</div>
        </aside>
      </div>
      <footer className="broker-footer"><span>USD virtual · cotações de referência · últimas 100 execuções na tela, histórico completo no CSV</span><span>2 DogBanks · A controle fixo · B SDK/USM</span></footer>
    </main>
    <dialog ref={comparisonDialog} className="broker-comparison-dialog" onCancel={(event) => { event.preventDefault(); if (!busy) setComparisonOpen(false); }}>
      <form onSubmit={(event) => { event.preventDefault(); startComparison(); }}>
        <div className="broker-dialog-heading"><h2>Comparar os três cenários</h2><button type="button" aria-label="Fechar comparação" disabled={busy} onClick={() => setComparisonOpen(false)}><X size={17} /></button></div>
        <p>A é controle fixo. B alterna USM/eBPF e SDK. Cada máquina mede um HTTP local por trade e publica os resultados depois. São três cenários; 6 blocos completam o ciclo de posições.</p>
        <div className="broker-dialog-topology"><span>EC2 A · DogBank controle</span><span>→</span><span>EC2 B · DogBank SDK/USM</span></div>
        <div className="broker-dialog-presets"><button type="button" disabled={busy} onClick={() => setComparison({ rate: 20, repetitions: 1, warmup_seconds: 5, duration_seconds: 10 })}>Piloto rápido</button><button type="button" disabled={busy} onClick={() => setComparison({ rate: 20, repetitions: 6, warmup_seconds: 60, duration_seconds: 60 })}>Ciclo balanceado</button><button type="button" disabled={busy} onClick={() => setComparison({ rate: 50, repetitions: 12, warmup_seconds: 60, duration_seconds: 120 })}>Exploratório longo</button></div>
        <div className="broker-dialog-fields">{[['rate', 'Operações/s', 1, 500], ['repetitions', 'Blocos', 1, 30], ['warmup_seconds', 'Aquecimento (s)', 5, 300], ['duration_seconds', 'Medição (s)', 5, 600]].map(([key, label, min, max]) => <label key={key} className="broker-field">{label}<input aria-label={`Comparação: ${label}`} type="number" required min={min} max={max} value={comparison[key]} disabled={busy} onChange={(event) => setComparison({ ...comparison, [key]: Number(event.target.value) })} /></label>)}</div>
        <p>{comparison.repetitions * 3} rodadas · estimativa de {Math.ceil(3 * comparison.repetitions * (comparison.warmup_seconds + comparison.duration_seconds + 20) / 60)} min. O robô e as ordens pausam durante a campanha; a carteira é preservada.</p>
        {(comparison.repetitions < 6 || comparison.warmup_seconds < 60 || comparison.duration_seconds < 60) && <p className="broker-dialog-warning">Configuração de piloto: valida funcionamento, sem conclusão estável de overhead.</p>}
        <p className="broker-dialog-warning">Resultado exploratório. Nem aumento observado nem intervalo incluindo zero determinam, sozinhos, segurança em trading.</p>
        {error && <p role="alert" className="broker-dialog-warning">{error}</p>}
        <button className="broker-primary" disabled={busy || data?.benchmark_active} type="submit">{busy ? 'Iniciando…' : 'Iniciar comparação sequencial'}</button>
        <Link to="/latency-lab" className="broker-dialog-link">Diagnósticos: Agent, fila assíncrona e cronômetros; resultados ↗</Link>
      </form>
    </dialog>
  </div>;
}
