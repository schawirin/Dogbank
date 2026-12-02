// src/pages/PixTransferPage.jsx
import React, { useMemo, useState, useEffect } from 'react';
import { useNavigate } from 'react-router-dom';
import { useAuth } from '../hooks/useAuth';
import accountService from '../services/accountService';
import pixService from '../services/pixService';
import Button from '../components/common/Button';
import Alert from '../components/common/Alert';
import PixStepIndicator from '../components/pix/PixStepIndicator';
import PixAside from '../components/pix/PixAside';
import { ChevronLeft, UserRound, AtSign, ArrowRight } from 'lucide-react';

const PIX_RECIPIENT_LIMIT = 6;

const DEFAULT_RECIPIENTS = [
  {
    name: 'Pedro Silva',
    pixKey: 'pedro.silva@dogbank.com',
    bank: 'BearBank',
    defaultAmount: 50,
  },
  {
    name: 'Eliane Oliveira',
    pixKey: 'eliane.oliveira@dogbank.com',
    bank: 'FoxBank',
    defaultAmount: 82.86,
  },
  {
    name: 'Renato Almeida',
    pixKey: 'renato.almeida@dogbank.com',
    bank: 'DOG BANK',
    defaultAmount: 100,
  },
];

const parseCurrencyInput = (value) => parseFloat(String(value).replace(/\./g, '').replace(',', '.'));

const formatAmountInput = (value) => {
  const numeric = Number(value);
  if (!Number.isFinite(numeric)) return '';
  return numeric % 1 === 0
    ? String(numeric)
    : numeric.toFixed(2).replace('.', ',');
};

const loadSavedRecipients = (storageKey) => {
  try {
    const parsed = JSON.parse(localStorage.getItem(storageKey) || '[]');
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
};

const saveRecipient = (storageKey, recipient) => {
  const current = loadSavedRecipients(storageKey);
  const next = [
    recipient,
    ...current.filter((item) => item.pixKey !== recipient.pixKey),
  ].slice(0, PIX_RECIPIENT_LIMIT);
  localStorage.setItem(storageKey, JSON.stringify(next));
  return next;
};

const PixTransferPage = () => {
  const { user } = useAuth();
  const navigate = useNavigate();

  /* ------------ STATE ------------ */
  const [pixKey, setPixKey] = useState('');
  const [amount, setAmount] = useState('');
  const [description, setDescription] = useState('');

  // erros & loading
  const [pixKeyError, setPixKeyError] = useState('');
  const [amountError, setAmountError] = useState('');
  const [generalError, setGeneralError] = useState('');
  const [loading] = useState(false);
  const [validatingKey, setValidatingKey] = useState(false);

  // dados auxiliares
  const [accountData, setAccountData] = useState(null);
  const [recipientInfo, setRecipientInfo] = useState(null);
  const [savedRecipients, setSavedRecipients] = useState([]);
  const availableBalance = accountData?.saldo ?? accountData?.balance ?? 0;

  const recipientMemoryKey = useMemo(() => {
    const cpf = user?.cpf || localStorage.getItem('cpf') || 'global';
    return `dogbank_pix_recipients_${cpf}`;
  }, [user]);

  const recommendedRecipients = useMemo(() => {
    const currentPixKey = user?.chavePix || localStorage.getItem('chavePix') || '';
    const byKey = new Map();

    [...savedRecipients, ...DEFAULT_RECIPIENTS].forEach((recipient) => {
      if (!recipient?.pixKey || recipient.pixKey === currentPixKey) return;
      if (!byKey.has(recipient.pixKey)) {
        byKey.set(recipient.pixKey, recipient);
      }
    });

    return Array.from(byKey.values()).slice(0, PIX_RECIPIENT_LIMIT);
  }, [savedRecipients, user]);

  useEffect(() => {
    setSavedRecipients(loadSavedRecipients(recipientMemoryKey));
  }, [recipientMemoryKey]);

  /* ------------ EFFECT: carregar saldo ------------ */
  useEffect(() => {
    const loadAccount = async () => {
      try {
        // Tenta pegar CPF do contexto ou do localStorage
        const cpf = user?.cpf || localStorage.getItem('cpf');
        if (cpf) {
          const data = await accountService.getAccountInfo(cpf);
          setAccountData(data);
        }
      } catch (err) {
        console.error(err);
        setGeneralError(
          'Não foi possível carregar os dados da conta. Tente novamente mais tarde.',
        );
      }
    };
    loadAccount();
  }, [user]);

  /* ------------ VALIDADORES ------------ */
  const validateAmount = () => {
    const numeric = parseCurrencyInput(amount);
    if (!amount.trim() || Number.isNaN(numeric) || numeric <= 0) {
      setAmountError('Digite um valor válido e maior que zero');
      return false;
    }
    if (accountData && numeric > availableBalance) {
      setAmountError('Saldo insuficiente');
      return false;
    }
    setAmountError('');
    return true;
  };

  // Consulta a chave no DICT. Devolve os dados do recebedor (ou null), para o submit não
  // depender do state, que só atualiza no próximo render.
  const validatePixKey = async () => {
    if (!pixKey.trim()) {
      setPixKeyError('Digite uma chave PIX');
      return null;
    }
    try {
      setValidatingKey(true);
      const result = await pixService.validatePixKey(pixKey.trim());

      if (result.valid) {
        const recebedor = result.user ?? { nome: 'Destinatário', banco: '' };
        setRecipientInfo(recebedor);
        setPixKeyError('');
        return recebedor;
      }

      setRecipientInfo(null);
      setPixKeyError(result.error || 'Chave PIX inválida');
      return null;
    } catch (err) {
      console.error(err);
      setRecipientInfo(null);
      setPixKeyError('Erro na validação da chave PIX');
      return null;
    } finally {
      setValidatingKey(false);
    }
  };

  /* ------------ EFFECT: validar a chave enquanto digita ------------ */
  useEffect(() => {
    const key = pixKey.trim();
    if (key.length < 5) {
      setPixKeyError('');
      return undefined;
    }
    const timer = setTimeout(() => { validatePixKey(); }, 700);
    return () => clearTimeout(timer);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [pixKey]);

  /* ------------ HANDLERS ------------ */
  const handleAmountChange = (e) => {
    const raw = e.target.value.replace(/[^\d,.]/g, '');
    const parts = raw.split(/[,.]/);
    if (parts.length === 1) {
      setAmount(parts[0]);
    } else {
      const integer = parts[0];
      const decimal = parts.slice(1).join('').slice(0, 2);
      setAmount(`${integer},${decimal}`);
    }
  };

  const handleSubmit = async (e) => {
    e.preventDefault();
    setGeneralError('');

    const amountOk = validateAmount();
    const recebedor = await validatePixKey();
    if (!amountOk || !recebedor) return;

    const numericAmount = parseCurrencyInput(amount);
    const normalizedPixKey = pixKey.trim();
    const remembered = saveRecipient(recipientMemoryKey, {
      name: recebedor.nome || normalizedPixKey,
      pixKey: normalizedPixKey,
      bank: recebedor.banco || '',
      defaultAmount: numericAmount,
      lastUsedAt: new Date().toISOString(),
    });
    setSavedRecipients(remembered);

    // ✅ CORREÇÃO: Usar rota relativa para funcionar dentro do MainLayout
    navigate('/dashboard/pix/confirm', {
      state: {
        pixKey: normalizedPixKey,
        amount: numericAmount.toFixed(2),
        description: description.trim(),
        receiverName: recebedor.nome || '',
        receiverBank: recebedor.banco || '',
        receiverDocument: recebedor.documento || '',
        receiverAgency: recebedor.agencia || '',
        receiverAccount: recebedor.conta || '',
        endToEndId: recebedor.endToEndId,
        sourceAccountId: accountData?.id,
        balance: availableBalance,
      },
    });
  };

  const handleQuickAmount = (value) => {
    setAmount(value.toString());
    setAmountError('');
  };

  const handleRecipientSuggestion = (recipient) => {
    setPixKey(recipient.pixKey);
    setRecipientInfo({
      nome: recipient.name,
      banco: recipient.bank || '',
    });
    if (recipient.defaultAmount) {
      setAmount(formatAmountInput(recipient.defaultAmount));
      setAmountError('');
    }
    setPixKeyError('');
  };

  /* ------------ UTILS ------------ */
  const formatCurrency = (val) =>
    new Intl.NumberFormat('pt-BR', { style: 'currency', currency: 'BRL' }).format(val);

  const getPixKeyPlaceholder = () => {
    if (pixKey.includes('@')) return 'Digite o e-mail PIX';
    if (pixKey.match(/^\d/)) return 'Digite o CPF ou telefone';
    return 'CPF, e-mail, telefone ou chave';
  };

  /* ------------ RENDER ------------ */
  const numericAmount = parseCurrencyInput(amount);
  const hasAmount = Number.isFinite(numericAmount) && numericAmount > 0;
  const balanceAfter = hasAmount && accountData ? availableBalance - numericAmount : null;
  const insufficient = balanceAfter !== null && balanceAfter < 0;
  const keyValid = Boolean(recipientInfo) && !pixKeyError && !validatingKey;
  const initials = (recipientInfo?.nome || '?')
    .split(' ').filter(Boolean).slice(0, 2).map((w) => w[0]).join('').toUpperCase();

  const fieldBase = 'w-full rounded-xl border bg-white focus:outline-none transition-all duration-200';
  const fieldOk = 'border-slate-200 hover:border-slate-300 focus:border-purple-500 focus:ring-4 focus:ring-purple-100';
  const fieldBad = 'border-red-300 focus:border-red-500 focus:ring-4 focus:ring-red-100';

  return (
    <div className="max-w-5xl mx-auto">
      {/* Topo: voltar, título e saldo */}
      <div className="flex items-center justify-between gap-3 mb-2 animate-slide-up">
        <div className="flex items-center gap-3">
          <button
            onClick={() => navigate('/dashboard')}
            className="w-9 h-9 rounded-full bg-white border border-slate-200 flex items-center justify-center text-slate-500 hover:text-purple-600 hover:border-purple-200 hover:-translate-x-0.5 transition-all"
            aria-label="Voltar"
          >
            <ChevronLeft className="w-5 h-5" />
          </button>
          <div>
            <h1 className="text-xl font-bold text-slate-800 leading-tight">Enviar PIX</h1>
            <p className="text-xs text-slate-500">Instantâneo, 24h por dia</p>
          </div>
        </div>
        {accountData && (
          <div className="text-right lg:hidden">
            <p className="text-[11px] text-slate-500 leading-none mb-1">Saldo disponível</p>
            <p className="text-base font-bold text-slate-800 leading-none tabular-nums">{formatCurrency(availableBalance)}</p>
          </div>
        )}
      </div>

      <PixStepIndicator current={1} />

      {generalError && (
        <Alert type="error" message={generalError} onClose={() => setGeneralError('')} className="mb-3" />
      )}

      <div className="grid grid-cols-1 lg:grid-cols-[minmax(0,1fr)_300px] gap-4 items-start">
      <form onSubmit={handleSubmit} className="stagger-children space-y-3">
        {/* 1. Destinatário */}
        <section className="bg-white border border-slate-200/70 rounded-2xl p-4 shadow-sm">
          <div className="flex items-center justify-between mb-2">
            <label htmlFor="pix-key" className="text-sm font-semibold text-slate-800">Para quem?</label>
            {keyValid && <span className="text-[11px] font-medium text-green-600 pop-in">Chave verificada</span>}
          </div>

          {recommendedRecipients.length > 0 && (
            <div className="flex gap-2 overflow-x-auto pb-2 -mx-1 px-1 snap-x">
              {recommendedRecipients.map((recipient) => {
                const selected = pixKey.trim() === recipient.pixKey;
                return (
                  <button
                    key={recipient.pixKey}
                    type="button"
                    onClick={() => handleRecipientSuggestion(recipient)}
                    className={`snap-start shrink-0 flex items-center gap-2 rounded-full border pl-1.5 pr-3 py-1 text-left transition-all duration-200 hover:-translate-y-0.5 ${
                      selected
                        ? 'border-purple-500 bg-purple-50 ring-2 ring-purple-100'
                        : 'border-slate-200 bg-white hover:border-purple-300'
                    }`}
                    disabled={loading || validatingKey}
                  >
                    <span className={`w-7 h-7 rounded-full flex items-center justify-center text-xs font-bold ${selected ? 'bg-purple-600 text-white' : 'bg-purple-100 text-purple-700'}`}>
                      {recipient.name.split(' ').slice(0, 2).map((w) => w[0]).join('')}
                    </span>
                    <span className="leading-tight">
                      <span className="block text-sm font-semibold text-slate-900 whitespace-nowrap">{recipient.name.split(' ')[0]}</span>
                      <span className="block text-[10px] text-slate-500 whitespace-nowrap">{recipient.bank || 'PIX'}</span>
                    </span>
                  </button>
                );
              })}
            </div>
          )}

          <div className="relative">
            <AtSign className="w-4 h-4 text-slate-400 absolute left-3.5 top-1/2 -translate-y-1/2" />
            <input
              id="pix-key"
              type="text"
              value={pixKey}
              onChange={(e) => { setPixKey(e.target.value); setRecipientInfo(null); }}
              placeholder={getPixKeyPlaceholder()}
              autoComplete="off"
              className={`${fieldBase} pl-10 pr-10 py-3 text-base ${pixKeyError ? fieldBad : fieldOk}`}
              disabled={loading}
            />
            <div className="absolute right-3 top-1/2 -translate-y-1/2">
              {validatingKey && <div className="animate-spin rounded-full h-4 w-4 border-2 border-purple-500 border-t-transparent" />}
              {keyValid && (
                <span className="pop-in flex w-5 h-5 rounded-full bg-green-500 items-center justify-center">
                  <svg className="w-3 h-3 text-white" fill="none" stroke="currentColor" viewBox="0 0 24 24"><path strokeLinecap="round" strokeLinejoin="round" strokeWidth={3} d="M5 13l4 4L19 7" /></svg>
                </span>
              )}
            </div>
          </div>

          {pixKeyError && <p className="mt-2 text-sm text-red-600 shake">{pixKeyError}</p>}

          {keyValid && (
            <div className="mt-3 flex items-center gap-3 rounded-xl bg-green-50 border border-green-100 px-3 py-2 animate-slide-up">
              <span className="w-9 h-9 rounded-full bg-green-600 text-white text-sm font-bold flex items-center justify-center">{initials}</span>
              <div className="min-w-0 leading-tight">
                <p className="text-sm font-semibold text-green-900 truncate">{recipientInfo.nome}</p>
                <p className="text-xs text-green-700 truncate">
                  {[recipientInfo.banco || 'Banco não informado', recipientInfo.documento].filter(Boolean).join(' · ')}
                </p>
              </div>
            </div>
          )}
        </section>

        {/* 2. Valor */}
        <section className="bg-white border border-slate-200/70 rounded-2xl p-4 shadow-sm">
          <label htmlFor="pix-amount" className="block text-sm font-semibold text-slate-800 mb-2">Quanto?</label>
          <div className="relative">
            <span className="absolute left-4 top-1/2 -translate-y-1/2 text-xl font-bold text-slate-400">R$</span>
            <input
              id="pix-amount"
              type="text"
              inputMode="decimal"
              value={amount}
              onChange={handleAmountChange}
              placeholder="0,00"
              className={`${fieldBase} pl-14 pr-4 py-3 text-3xl font-bold tabular-nums text-slate-900 ${amountError || insufficient ? fieldBad : fieldOk}`}
              disabled={loading}
            />
          </div>

          <div className="h-5 mt-1.5 text-xs">
            {amountError ? (
              <p className="text-red-600 shake">{amountError}</p>
            ) : insufficient ? (
              <p className="text-red-600 shake">Saldo insuficiente para este valor</p>
            ) : balanceAfter !== null ? (
              <p className="text-slate-500 animate-slide-up">Saldo após o envio: <span className="font-semibold text-slate-700 tabular-nums">{formatCurrency(balanceAfter)}</span></p>
            ) : null}
          </div>

          <div className="flex gap-1.5 flex-wrap mt-1">
            {[10, 20, 50, 100, 200, 500].map((value) => {
              const selected = hasAmount && numericAmount === value;
              return (
                <button
                  key={value}
                  type="button"
                  onClick={() => handleQuickAmount(value)}
                  className={`px-3 py-1 text-sm font-semibold rounded-full border transition-all duration-200 active:scale-95 ${
                    selected
                      ? 'bg-purple-600 border-purple-600 text-white'
                      : 'border-slate-200 text-slate-700 hover:border-purple-300 hover:bg-purple-50'
                  }`}
                >
                  {value}
                </button>
              );
            })}
          </div>

          <input
            id="pix-description"
            type="text"
            value={description}
            onChange={(e) => setDescription(e.target.value)}
            placeholder="Mensagem (opcional)"
            aria-label="Mensagem opcional, aparece no comprovante"
            className={`${fieldBase} mt-3 px-4 py-2.5 text-sm ${fieldOk}`}
            disabled={loading}
          />
        </section>

        {/* 3. Ação */}
        <div className="sticky bottom-2 z-10">
          <Button
            type="submit"
            variant="primary"
            size="lg"
            fullWidth
            disabled={loading || validatingKey || !pixKey.trim() || !amount.trim() || insufficient}
            className="btn-shine group py-3.5 text-base font-bold rounded-2xl shadow-lg shadow-purple-500/25 disabled:opacity-50 disabled:shadow-none disabled:cursor-not-allowed"
          >
            <span className="flex items-center justify-center gap-2">
              {hasAmount ? `Continuar · ${formatCurrency(numericAmount)}` : 'Continuar'}
              <ArrowRight className="w-5 h-5 transition-transform duration-200 group-hover:translate-x-1" />
            </span>
          </Button>
        </div>
      </form>

      <PixAside
        balance={availableBalance}
        balanceAfter={balanceAfter}
        recipients={recommendedRecipients}
        onPick={handleRecipientSuggestion}
        selectedKey={pixKey.trim()}
      />
      </div>
    </div>
  );
};

export default PixTransferPage;
