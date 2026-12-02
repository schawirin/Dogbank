import React from 'react';
import { Check } from 'lucide-react';

const STEPS = [
  { id: 1, label: 'Destinatário' },
  { id: 2, label: 'Confirmar' },
  { id: 3, label: 'Comprovante' },
];

/**
 * Indicador de progresso do fluxo PIX (3 passos), com barra que enche e anel no passo atual.
 *
 * Props:
 *  - current: 1 | 2 | 3 (step ativo)
 */
const PixStepIndicator = ({ current = 1 }) => {
  return (
    <div className="flex items-center justify-center gap-2 mb-3" role="list" aria-label="Etapas do PIX">
      {STEPS.map((step, idx) => {
        const isActive = current === step.id;
        const isCompleted = current > step.id;
        return (
          <React.Fragment key={step.id}>
            <div className="flex items-center gap-1.5" role="listitem" aria-current={isActive ? 'step' : undefined}>
              <div
                className={`w-6 h-6 rounded-full flex items-center justify-center text-[11px] font-bold transition-colors ${
                  isCompleted
                    ? 'bg-purple-600 text-white'
                    : isActive
                    ? 'bg-purple-600 text-white pulse-ring'
                    : 'bg-slate-200 text-slate-500'
                }`}
              >
                {isCompleted ? <Check className="w-3.5 h-3.5 pop-in" /> : step.id}
              </div>
              <span
                className={`text-xs font-medium hidden sm:inline ${
                  isActive ? 'text-purple-700' : isCompleted ? 'text-slate-700' : 'text-slate-400'
                }`}
              >
                {step.label}
              </span>
            </div>
            {idx < STEPS.length - 1 && (
              <div className="relative w-8 sm:w-14 h-0.5 rounded-full bg-slate-200 overflow-hidden">
                {isCompleted && <div className="absolute inset-0 bg-purple-600 step-fill" />}
              </div>
            )}
          </React.Fragment>
        );
      })}
    </div>
  );
};

export default PixStepIndicator;
