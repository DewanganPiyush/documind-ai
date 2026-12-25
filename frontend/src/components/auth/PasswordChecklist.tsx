import { CheckCircle2, Circle } from 'lucide-react';
import {
  MAX_BCRYPT_BYTES,
  MIN_PASSWORD_CODE_POINTS,
  type PasswordValidationResult,
} from '../../utils/validation';

export interface PasswordChecklistProps {
  readonly id?: string;
  readonly validation: PasswordValidationResult;
}

export function PasswordChecklist({ id, validation }: PasswordChecklistProps) {
  const byteOk = validation.byteLength <= MAX_BCRYPT_BYTES;
  const rules = [
    {
      label: `At least ${MIN_PASSWORD_CODE_POINTS} characters`,
      met: validation.codePointLength >= MIN_PASSWORD_CODE_POINTS,
    },
    { label: 'At least one letter', met: validation.hasLetter },
    { label: 'At least one digit', met: validation.hasDigit },
    {
      label: `At most ${MAX_BCRYPT_BYTES} UTF-8 bytes (${validation.byteLength}/${MAX_BCRYPT_BYTES})`,
      met: byteOk && validation.byteLength > 0,
      invalid: !byteOk,
    },
  ];

  return (
    <ul id={id} className="mt-2 space-y-1 text-xs text-slate-600" aria-live="polite">
      {rules.map((rule) => {
        const colorClass = rule.invalid
          ? 'text-rose-700'
          : rule.met
            ? 'text-emerald-700'
            : 'text-slate-500';
        return (
          <li key={rule.label} className={`flex items-center gap-1.5 ${colorClass}`}>
            {rule.met ? (
              <CheckCircle2 aria-hidden="true" className="size-3.5 shrink-0" />
            ) : (
              <Circle aria-hidden="true" className="size-3.5 shrink-0" />
            )}
            <span>{rule.label}</span>
          </li>
        );
      })}
    </ul>
  );
}
