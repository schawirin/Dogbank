import React from 'react';
import { ShieldCheck, Zap, FileText } from 'lucide-react';

const formatBRL = (value) =>
  new Intl.NumberFormat('pt-BR', { style: 'currency', currency: 'BRL' }).format(value);

/**
 * Coluna lateral do fluxo PIX (só em telas largas): saldo, saldo após o envio,
 * contatos recentes e lembretes de segurança. Ocupa o espaço que sobrava ao redor do formulário.
 *
 * Props: balance, balanceAfter (opcional), recipients, onPick (opcional), selectedKey (opcional)
 */
const PixAside = ({ balance, balanceAfter = null, recipients = [], onPick, selectedKey = '' }) => (
  <aside className="hidden lg:block space-y-3 animate-slide-up">
    <section className="rounded-2xl p-4 text-white bg-gradient-to-br from-purple-600 to-violet-700 shadow-lg shadow-purple-500/20">
      <p className="text-xs text-purple-100">Saldo disponível</p>
      <p className="text-2xl font-bold tabular-nums leading-tight">{formatBRL(balance || 0)}</p>
      {balanceAfter !== null && (
        <p className={`mt-2 text-xs ${balanceAfter < 0 ? 'text-red-200' : 'text-purple-100'}`}>
          Após o envio:{' '}
          <span className="font-semibold tabular-nums">{formatBRL(balanceAfter)}</span>
        </p>
      )}
    </section>

    {recipients.length > 0 && onPick && (
      <section className="bg-white border border-slate-200/70 rounded-2xl p-4 shadow-sm">
        <h3 className="text-sm font-semibold text-slate-800 mb-2">Recentes</h3>
        <ul className="space-y-1">
          {recipients.slice(0, 5).map((recipient) => {
            const selected = selectedKey === recipient.pixKey;
            return (
              <li key={recipient.pixKey}>
                <button
                  type="button"
                  onClick={() => onPick(recipient)}
                  className={`w-full flex items-center gap-2.5 rounded-xl px-2 py-1.5 text-left transition-colors ${
                    selected ? 'bg-purple-50' : 'hover:bg-slate-50'
                  }`}
                >
                  <span className="w-8 h-8 rounded-full bg-purple-100 text-purple-700 text-xs font-bold flex items-center justify-center flex-shrink-0">
                    {recipient.name.split(' ').slice(0, 2).map((w) => w[0]).join('')}
                  </span>
                  <span className="min-w-0 leading-tight">
                    <span className="block text-sm font-medium text-slate-900 truncate">{recipient.name}</span>
                    <span className="block text-[11px] text-slate-500 truncate">{recipient.bank || recipient.pixKey}</span>
                  </span>
                </button>
              </li>
            );
          })}
        </ul>
      </section>
    )}

    <section className="bg-white border border-slate-200/70 rounded-2xl p-4 shadow-sm">
      <h3 className="text-sm font-semibold text-slate-800 mb-2">Como funciona</h3>
      <ul className="space-y-2 text-xs text-slate-600">
        <li className="flex items-start gap-2"><Zap className="w-4 h-4 mt-0.5 text-purple-600 flex-shrink-0" />Cai na conta do destinatário em segundos, 24h por dia.</li>
        <li className="flex items-start gap-2"><ShieldCheck className="w-4 h-4 mt-0.5 text-green-600 flex-shrink-0" />Confirmação com a sua senha de 6 dígitos.</li>
        <li className="flex items-start gap-2"><FileText className="w-4 h-4 mt-0.5 text-slate-500 flex-shrink-0" />Comprovante na hora, para compartilhar ou imprimir.</li>
      </ul>
    </section>
  </aside>
);

export default PixAside;
