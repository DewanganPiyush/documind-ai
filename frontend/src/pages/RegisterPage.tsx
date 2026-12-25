import { FileText } from 'lucide-react';
import { useRef, useState, type FormEvent } from 'react';
import { Link, useNavigate } from 'react-router';
import { getUserFriendlyErrorMessage, parseApiError, toFieldErrorMap } from '../api/errors';
import { PasswordChecklist } from '../components/auth/PasswordChecklist';
import { Alert, Button, Card, CardContent } from '../components/ui';
import { useAuth } from '../hooks/useAuth';
import { validateEmail, validateFullName, validatePassword } from '../utils/validation';

export function RegisterPage() {
  const { register } = useAuth();
  const navigate = useNavigate();

  const [fullName, setFullName] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [formError, setFormError] = useState<{
    message: string;
    traceId?: string;
    duplicateEmail?: boolean;
  } | null>(null);
  const [submitting, setSubmitting] = useState(false);

  const submittingRef = useRef(false);
  const passwordValidation = validatePassword(password);

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (submittingRef.current) {
      return;
    }

    const nextFieldErrors: Record<string, string> = {};
    const nameError = validateFullName(fullName);
    if (nameError) {
      nextFieldErrors.fullName = nameError;
    }
    const emailError = validateEmail(email);
    if (emailError) {
      nextFieldErrors.email = emailError;
    }
    if (!passwordValidation.valid) {
      nextFieldErrors.password = passwordValidation.errors[0];
    }
    if (confirmPassword !== password) {
      nextFieldErrors.confirmPassword = 'Passwords do not match.';
    }

    setFieldErrors(nextFieldErrors);
    setFormError(null);

    if (Object.keys(nextFieldErrors).length > 0) {
      return;
    }

    submittingRef.current = true;
    setSubmitting(true);
    try {
      const normalizedEmail = email.trim();
      await register({
        fullName: fullName.trim(),
        email: normalizedEmail,
        password,
      });
      navigate('/login', {
        replace: true,
        state: {
          prefillEmail: normalizedEmail,
          notice: 'Account created. Please sign in.',
          noticeVariant: 'success',
        },
      });
    } catch (rawError: unknown) {
      const apiError = parseApiError(rawError);
      if (apiError.isCanceled) {
        return;
      }
      if (apiError.errorCode === 'EMAIL_ALREADY_EXISTS') {
        setFormError({
          message: 'An account with this email already exists.',
          traceId: apiError.traceId,
          duplicateEmail: true,
        });
        return;
      }
      const mappedFields = toFieldErrorMap(apiError);
      setFieldErrors(mappedFields);
      if (Object.keys(mappedFields).length === 0) {
        setFormError({
          message: getUserFriendlyErrorMessage(apiError),
          traceId: apiError.traceId,
        });
      }
    } finally {
      submittingRef.current = false;
      setSubmitting(false);
    }
  }

  return (
    <main className="mx-auto flex min-h-screen max-w-md flex-col justify-center px-4 py-12">
      <div className="mb-6 flex flex-col items-center text-center">
        <span className="flex size-12 items-center justify-center rounded-xl bg-indigo-600 text-white shadow-sm">
          <FileText aria-hidden="true" className="size-6" />
        </span>
        <h1 className="mt-4 text-2xl font-semibold tracking-tight text-slate-900">
          Create your account
        </h1>
        <p className="mt-1 text-sm text-slate-600">
          Upload PDFs and ask grounded questions with page-level citations.
        </p>
      </div>

      <Card>
        <CardContent>
          <form onSubmit={(e) => void handleSubmit(e)} noValidate className="space-y-4">
            {formError && (
              <Alert
                variant="error"
                traceId={formError.traceId}
                action={
                  formError.duplicateEmail ? (
                    <Link
                      to="/login"
                      state={{ prefillEmail: email.trim() }}
                      className="text-sm font-medium text-rose-900 underline"
                    >
                      Sign in with this email
                    </Link>
                  ) : undefined
                }
              >
                {formError.message}
              </Alert>
            )}

            <div>
              <label htmlFor="register-full-name" className="block text-sm font-medium text-slate-700">
                Full name
              </label>
              <input
                id="register-full-name"
                name="fullName"
                type="text"
                autoComplete="name"
                value={fullName}
                onChange={(e) => setFullName(e.target.value)}
                aria-invalid={Boolean(fieldErrors.fullName)}
                aria-describedby={fieldErrors.fullName ? 'register-full-name-error' : undefined}
                disabled={submitting}
                className="mt-1 block w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm text-slate-900 shadow-sm focus:border-indigo-600 focus:outline-2 focus:outline-offset-0 focus:outline-indigo-600 disabled:bg-slate-100"
              />
              {fieldErrors.fullName && (
                <p id="register-full-name-error" className="mt-1 text-xs text-rose-700">
                  {fieldErrors.fullName}
                </p>
              )}
            </div>

            <div>
              <label htmlFor="register-email" className="block text-sm font-medium text-slate-700">
                Email address
              </label>
              <input
                id="register-email"
                name="email"
                type="email"
                autoComplete="email"
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                aria-invalid={Boolean(fieldErrors.email)}
                aria-describedby={fieldErrors.email ? 'register-email-error' : undefined}
                disabled={submitting}
                className="mt-1 block w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm text-slate-900 shadow-sm focus:border-indigo-600 focus:outline-2 focus:outline-offset-0 focus:outline-indigo-600 disabled:bg-slate-100"
              />
              {fieldErrors.email && (
                <p id="register-email-error" className="mt-1 text-xs text-rose-700">
                  {fieldErrors.email}
                </p>
              )}
            </div>

            <div>
              <label htmlFor="register-password" className="block text-sm font-medium text-slate-700">
                Password
              </label>
              <input
                id="register-password"
                name="password"
                type="password"
                autoComplete="new-password"
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                aria-invalid={Boolean(fieldErrors.password)}
                aria-describedby={
                  fieldErrors.password
                    ? 'register-password-error register-password-rules'
                    : 'register-password-rules'
                }
                disabled={submitting}
                className="mt-1 block w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm text-slate-900 shadow-sm focus:border-indigo-600 focus:outline-2 focus:outline-offset-0 focus:outline-indigo-600 disabled:bg-slate-100"
              />
              {fieldErrors.password && (
                <p id="register-password-error" className="mt-1 text-xs text-rose-700">
                  {fieldErrors.password}
                </p>
              )}
              <PasswordChecklist id="register-password-rules" validation={passwordValidation} />
            </div>

            <div>
              <label
                htmlFor="register-confirm-password"
                className="block text-sm font-medium text-slate-700"
              >
                Confirm password
              </label>
              <input
                id="register-confirm-password"
                name="confirmPassword"
                type="password"
                autoComplete="new-password"
                value={confirmPassword}
                onChange={(e) => setConfirmPassword(e.target.value)}
                aria-invalid={Boolean(fieldErrors.confirmPassword)}
                aria-describedby={
                  fieldErrors.confirmPassword ? 'register-confirm-password-error' : undefined
                }
                disabled={submitting}
                className="mt-1 block w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm text-slate-900 shadow-sm focus:border-indigo-600 focus:outline-2 focus:outline-offset-0 focus:outline-indigo-600 disabled:bg-slate-100"
              />
              {fieldErrors.confirmPassword && (
                <p id="register-confirm-password-error" className="mt-1 text-xs text-rose-700">
                  {fieldErrors.confirmPassword}
                </p>
              )}
            </div>

            <Button type="submit" loading={submitting} className="w-full">
              Create account
            </Button>
          </form>
        </CardContent>
      </Card>

      <p className="mt-6 text-center text-sm text-slate-600">
        Already have an account?{' '}
        <Link
          to="/login"
          className="rounded font-medium text-indigo-600 hover:text-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
        >
          Sign in
        </Link>
      </p>
    </main>
  );
}
