// src/pages/PixConfirmPage.jsx
import React, { useState } from 'react';
import { useLocation, useNavigate } from 'react-router-dom';
import { useAuth } from '../hooks/useAuth';
import pixService from '../services/pixService';
import Button from '../components/common/Button';
import PixErrorModal from '../components/common/PixErrorModal';
import PixStepIndicator from '../components/pix/PixStepIndicator';
import PixAside from '../components/pix/PixAside';
import { ChevronLeft } from 'lucide-react';

const PixConfirmPage = () => {
  const { state } = useLocation();
  const navigate = useNavigate();
  const { user } = useAuth();

  const [password, setPassword] = useState('');
  const [loading, setLoading] = useState(false);
  const [counter, setCounter] = useState(null);
  
  // Estado do modal de erro
  const [showErrorModal, setShowErrorModal] = useState(false);
  const [errorType, setErrorType] = useState('generic');

  if (!state) {
    return (
      <div className="py-6 text-center">
        <div className="w-20 h-20 mx-auto mb-4 bg-gradient-to-br from-purple-100 to-violet-100 rounded-full flex items-center justify-center">
          <svg className="w-10 h-10 text-purple-500" fill="none" stroke="currentColor" viewBox="0 0 24 24">
            <path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M12 9v2m0 4h.01m-6.938 4h13.856c1.54 0 2.502-1.667 1.732-3L13.732 4c-.77-1.333-2.694-1.333-3.464 0L3.34 16c-.77 1.333.192 3 1.732 3z" />
          </svg>
        </div>
        <h2 className="text-xl font-bold text-neutral-900 mb-2">Dados do PIX ausentes</h2>
        <p className="text-neutral-600 mb-6">Volte e inicie uma nova transferência.</p>
        <Button onClick={() => navigate('/dashboard/pix')}>
          Voltar para PIX
        </Button>
      </div>
    );
  }

  // Garantir que amount seja número
  const rawAmount = state.amount;
  const amount = typeof rawAmount === 'string' ? parseFloat(rawAmount) : rawAmount;

  /**
   * Determina o tipo de erro para exibir no modal
   * Os detalhes técnicos são logados para o Datadog
   */
  const handleError = (err) => {
    // ========================================
    // LOG DETALHADO PARA DATADOG (APM + Logs)
    // ========================================
    const errorDetails = {
      timestamp: new Date().toISOString(),
      errorType: 'PIX_TRANSFER_ERROR',
      message: err.message,
      pixKey: state.pixKey,
      amount: amount,
      userId: user?.id || localStorage.getItem('userId'),
      accountId: state.sourceAccountId ?? user?.accountId ?? localStorage.getItem('accountId'),
      responseStatus: err.response?.status,
      responseData: err.response?.data,
      stack: err.stack,
    };

    // Log para console (será capturado pelo Datadog RUM/Logs)
    console.error('[PIX_ERROR] Falha na transferência PIX:', errorDetails);
    
    // Log estruturado adicional para facilitar busca no Datadog
    console.error('[DATADOG_TRACE]', JSON.stringify({
      dd: {
        service: 'dogbank-frontend',
        env: 'dogbank',
      },
      error: {
        kind: 'PIX_TRANSFER_FAILURE',
        message: err.message,
        stack: err.stack,
      },
      context: {
        pixKey: state.pixKey,
        amount: amount,
        timestamp: new Date().toISOString(),
      }
    }));

    // ========================================
    // DETERMINA TIPO DE ERRO PARA O MODAL
    // ========================================
    const msg = err.message || err.response?.data?.error || '';
    
    if (msg.includes('timeout') || msg.includes('Timeout') || msg.includes('não respondeu') || msg.includes('ECONNABORTED')) {
      setErrorType('timeout');
    } else if (msg.includes('Limite') || msg.includes('limit')) {
      setErrorType('limit');
    } else if (msg.includes('Saldo') || msg.includes('saldo') || msg.includes('balance')) {
      setErrorType('balance');
    } else {
      setErrorType('generic');
    }

    // Mostra o modal amigável
    setShowErrorModal(true);
  };

  const handleSubmit = async (e) => {
    e.preventDefault();
    setLoading(true);
    setCounter(3);

    // Simula a latência de 3 segundos com contador
    for (let i = 3; i > 0; i--) {
      // eslint-disable-next-line no-await-in-loop
      await new Promise((res) => setTimeout(res, 1000));
      setCounter(i - 1);
    }
    setCounter(null);

    try {
      // Executa PIX (validação no Banco Central + confirmação)
      // O timeout do Banco Central acontece AQUI!
      const receipt = await pixService.executePix({
        pixKey: state.pixKey,
        amount,
        description: state.description || '',
        password,
        sourceAccountId: state.sourceAccountId ?? user?.accountId ?? localStorage.getItem('accountId'),
        endToEndId: state.endToEndId,
      });

      // ✅ Sucesso - vai para o recibo
      navigate('/dashboard/pix/receipt', { state: receipt });
    } catch (err) {
      // Trata o erro com modal amigável + log detalhado
      handleError(err);
    } finally {
      setLoading(false);
    }
  };

  const handleRetry = () => {
    setShowErrorModal(false);
    setPassword('');
  };

  const handleCloseModal = () => {
    setShowErrorModal(false);
    navigate('/dashboard');
  };

  const formatCurrency = (value) => {
    return new Intl.NumberFormat('pt-BR', {
      style: 'currency',
      currency: 'BRL'
    }).format(value);
  };

  return (
    <div className="max-w-5xl mx-auto">
      {/* Modal de erro amigável */}
      <PixErrorModal
        isOpen={showErrorModal}
        onClose={handleCloseModal}
        onRetry={handleRetry}
        errorType={errorType}
      />

      {/* Topo compacto */}
      <div className="flex items-center gap-3 mb-3">
        <button
          onClick={() => navigate('/dashboard/pix')}
          disabled={loading}
          className="w-9 h-9 rounded-full bg-white border border-slate-200 flex items-center justify-center text-slate-500 hover:text-purple-600 hover:border-purple-200 transition-colors disabled:opacity-50"
          aria-label="Voltar"
        >
          <ChevronLeft className="w-5 h-5" />
        </button>
        <div>
          <h1 className="text-xl font-bold text-slate-800 leading-tight">Confirmar PIX</h1>
          <p className="text-xs text-slate-500">Revise os dados e confirme com a sua senha</p>
        </div>
      </div>

      <PixStepIndicator current={2} />

      {/* Loading Screen - Animação moderna */}
      {loading && (
        <div className="fixed inset-0 bg-gradient-to-br from-slate-50 to-purple-50 flex flex-col items-center justify-center z-50">
          <div className="text-center max-w-sm">
            {/* Animação de círculos pulsantes */}
            <div className="mb-8 relative">
              <div className="w-32 h-32 mx-auto relative">
                {/* Círculos animados */}
                <div className="absolute inset-0 rounded-full border-4 border-purple-200 animate-ping opacity-20"></div>
                <div className="absolute inset-2 rounded-full border-4 border-purple-300 animate-ping opacity-30" style={{ animationDelay: '0.2s' }}></div>
                <div className="absolute inset-4 rounded-full border-4 border-purple-400 animate-ping opacity-40" style={{ animationDelay: '0.4s' }}></div>
                
                {/* Círculo central com ícone */}
                <div className="absolute inset-0 flex items-center justify-center">
                  <div className="w-20 h-20 bg-gradient-to-br from-purple-500 to-violet-600 rounded-full flex items-center justify-center shadow-lg shadow-purple-500/30">
                    <svg className="w-10 h-10 text-white animate-pulse" fill="none" stroke="currentColor" viewBox="0 0 24 24">
                      <path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M13 10V3L4 14h7v7l9-11h-7z" />
                    </svg>
                  </div>
                </div>
                
                {/* Círculo de progresso */}
                <svg className="absolute inset-0 w-32 h-32 transform -rotate-90" viewBox="0 0 128 128">
                  <circle
                    cx="64"
                    cy="64"
                    r="60"
                    stroke="rgb(233, 213, 255)"
                    strokeWidth="4"
                    fill="none"
                  />
                  <circle
                    cx="64"
                    cy="64"
                    r="60"
                    stroke="url(#gradient)"
                    strokeWidth="4"
                    fill="none"
                    strokeDasharray="377"
                    strokeDashoffset={377 - (377 * (3 - (counter || 0))) / 3}
                    strokeLinecap="round"
                    className="transition-all duration-1000 ease-linear"
                  />
                  <defs>
                    <linearGradient id="gradient" x1="0%" y1="0%" x2="100%" y2="0%">
                      <stop offset="0%" stopColor="var(--brand-500)" />
                      <stop offset="100%" stopColor="var(--brand-700)" />
                    </linearGradient>
                  </defs>
                </svg>
              </div>
            </div>
            
            <div className="space-y-3">
              <h3 className="text-xl font-bold text-neutral-900">
                Processando seu PIX
              </h3>
              <p className="text-neutral-600">
                Aguarde enquanto processamos sua transferência...
              </p>
              {counter !== null && (
                <div className="flex items-center justify-center gap-2 mt-4">
                  <div className="text-3xl font-bold bg-gradient-to-r from-purple-600 to-violet-600 bg-clip-text text-transparent">
                    {counter}
                  </div>
                  <span className="text-neutral-500">segundos</span>
                </div>
              )}
            </div>

            {/* Indicador de etapas */}
            <div className="mt-8 flex justify-center gap-3">
              <div className="flex items-center gap-2">
                <div className="w-2 h-2 bg-purple-500 rounded-full animate-pulse"></div>
                <span className="text-xs text-neutral-500">Validando</span>
              </div>
              <div className="w-8 h-px bg-neutral-300 self-center"></div>
              <div className="flex items-center gap-2">
                <div className={`w-2 h-2 rounded-full ${counter && counter <= 2 ? 'bg-purple-500 animate-pulse' : 'bg-neutral-300'}`}></div>
                <span className="text-xs text-neutral-500">Processando</span>
              </div>
              <div className="w-8 h-px bg-neutral-300 self-center"></div>
              <div className="flex items-center gap-2">
                <div className={`w-2 h-2 rounded-full ${counter && counter <= 1 ? 'bg-purple-500 animate-pulse' : 'bg-neutral-300'}`}></div>
                <span className="text-xs text-neutral-500">Finalizando</span>
              </div>
            </div>
          </div>
        </div>
      )}

      <div className="grid grid-cols-1 lg:grid-cols-[minmax(0,1fr)_300px] gap-4 items-start">
      <div className="stagger-children space-y-3">
        {/* Resumo */}
        <section className="bg-white border border-slate-200/70 rounded-2xl p-4 shadow-sm">
          <p className="text-xs text-slate-500">Você vai enviar</p>
          <p className="text-4xl font-bold text-slate-900 leading-tight tabular-nums">
            {formatCurrency(amount)}
          </p>
          <div className="mt-3 flex items-center gap-3 rounded-xl bg-slate-50 px-3 py-2.5">
            <span className="w-10 h-10 rounded-full bg-purple-600 text-white text-sm font-bold flex items-center justify-center flex-shrink-0">
              {(state.receiverName || state.pixKey || '?').split(/[\s@]/).filter(Boolean).slice(0, 2).map((w) => w[0]).join('').toUpperCase()}
            </span>
            <div className="min-w-0 leading-tight">
              <p className="text-sm font-semibold text-slate-900 truncate">{state.receiverName || state.pixKey}</p>
              <p className="text-xs text-slate-500 truncate">
                {state.receiverBank ? `${state.receiverBank} · ` : ''}{state.pixKey}
              </p>
              {(state.receiverDocument || state.receiverAccount) && (
                <p className="text-xs text-slate-400 truncate">
                  {[state.receiverDocument && `CPF ${state.receiverDocument}`,
                    state.receiverAgency && `Ag ${state.receiverAgency}`,
                    state.receiverAccount && `Conta ${state.receiverAccount}`].filter(Boolean).join(' · ')}
                </p>
              )}
            </div>
          </div>
          {state.description && (
            <p className="mt-2 text-xs text-slate-500">Mensagem: <span className="text-slate-700">{state.description}</span></p>
          )}
        </section>

        {/* Senha */}
        <section className="bg-white border border-slate-200/70 rounded-2xl p-4 shadow-sm">
          <form onSubmit={handleSubmit}>
            <label htmlFor="pix-password" className="block text-sm font-semibold text-slate-800 mb-3 text-center">
              Digite sua senha de 6 dígitos
            </label>
            <div className="relative mx-auto w-fit">
              <div className="flex gap-2.5" aria-hidden="true">
                {Array.from({ length: 6 }).map((_, i) => {
                  const filled = i < password.length;
                  const active = i === password.length && !loading;
                  return (
                    <span
                      key={i}
                      className={`w-11 h-12 rounded-xl border-2 flex items-center justify-center transition-all duration-150 ${
                        filled ? 'border-purple-500 bg-purple-50' : active ? 'border-purple-400 ring-4 ring-purple-100' : 'border-slate-200 bg-white'
                      }`}
                    >
                      {filled ? (
                        <span key={`d${password.length}`} className="w-2.5 h-2.5 rounded-full bg-purple-700 pop-in" />
                      ) : active ? (
                        <span className="w-px h-5 bg-purple-500 pin-caret" />
                      ) : null}
                    </span>
                  );
                })}
              </div>
              <input
                id="pix-password"
                type="password"
                inputMode="numeric"
                pattern="[0-9]*"
                autoComplete="current-password"
                autoFocus
                value={password}
                onChange={(e) => setPassword(e.target.value.replace(/\D/g, '').slice(0, 6))}
                className="absolute inset-0 w-full h-full opacity-0 cursor-text"
                required
                disabled={loading}
                maxLength={6}
              />
            </div>

            <div className="sticky bottom-2 z-10 mt-4">
              <Button
                type="submit"
                disabled={loading || !password || password.length < 6}
                className="btn-shine w-full py-3.5 text-base font-bold rounded-2xl shadow-lg shadow-purple-500/25 disabled:opacity-50 disabled:shadow-none disabled:cursor-not-allowed"
              >
                <span className="flex items-center justify-center gap-2">
                  <svg className="w-4 h-4" fill="none" stroke="currentColor" viewBox="0 0 24 24">
                    <path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M12 15v2m-6 4h12a2 2 0 002-2v-6a2 2 0 00-2-2H6a2 2 0 00-2 2v6a2 2 0 002 2zm10-10V7a4 4 0 00-8 0v4h8z" />
                  </svg>
                  {loading ? 'Processando...' : `Confirmar e enviar ${formatCurrency(amount)}`}
                </span>
              </Button>
            </div>
          </form>
          <p className="mt-3 text-center text-[11px] text-slate-500">A transferência é irreversível após a confirmação.</p>
        </section>
      </div>

      <PixAside
        balance={state.balance ?? 0}
        balanceAfter={typeof state.balance === 'number' ? state.balance - amount : null}
      />
      </div>
    </div>
  );
};

export default PixConfirmPage;
