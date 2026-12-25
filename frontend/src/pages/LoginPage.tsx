import { FileText } from 'lucide-react';
import { useRef, useState, type FormEvent } from 'react';
import { Link, useLocation, useNavigate } from 'react-router';
import { getUserFriendlyErrorMessage, parseApiError, toFieldErrorMap } from '../api/errors';
import { Alert, Button, Card, CardContent } from '../components/ui';
import { useAuth } from '../hooks/useAuth';
import { isSafeInternalPath } from '../utils/validation';

interface LoginLocationState {
  readonly from?: unknown;
  readonly prefillEmail?: unknown;
  readonly notice?: unknown;
  readonly noticeVariant?: 'info' | 'success' | 'warning';
}

function readLocationState(state: unknown): LoginLocationState {
  if (typeof state === 'object' && state !== null && !Array.isArray(state)) {
    return state as LoginLocationState;
  }
  return {};
}

export function LoginPage() {
  const { login, sessionNotice, clearSessionNotice } = useAuth();
  const navigate = useNavigate();
  const location = useLocation();
  const locationState = readLocationState(location.state);

  const [email, setEmail] = useState<string>(() =>
    typeof locationState.prefillEmail === 'string' ? locationState.prefillEmail : '',
  );
  const [password, setPassword] = useState('');
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [formError, setFormError] = useState<{ message: string; traceId?: string } | null>(null);
  const [routeNoticeDismissed, setRouteNoticeDismissed] = useState(false);
  const [submitting, setSubmitting] = useState(false);

  const submittingRef = useRef(false);

  const routeNoticeMessage =
    !routeNoticeDismissed && typeof locationState.notice === 'string'
      ? locationState.notice
      : null;
  const routeNoticeVariant = locationState.noticeVariant ?? 'info';
  const activeNotice = routeNoticeMessage
    ? { variant: routeNoticeVariant, message: routeNoticeMessage }
    : sessionNotice;

  const dismissActiveNotice = () => {
    if (routeNoticeMessage) {
      setRouteNoticeDismissed(true);
    } else {
      clearSessionNotice();
    }
  };

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (submittingRef.current) {
      return;
    }

    const nextFieldErrors: Record<string, string> = {};
    const trimmedEmail = email.trim();
    if (trimmedEmail.length === 0) {
      nextFieldErrors.email = 'Email address is required.';
    }
    if (password.length === 0) {
      nextFieldErrors.password = 'Password is required.';
    }

    setFieldErrors(nextFieldErrors);
    setFormError(null);

    if (Object.keys(nextFieldErrors).length > 0) {
      return;
    }

    submittingRef.current = true;
    setSubmitting(true);
    try {
      await login({ email: trimmedEmail, password });
      const rawFrom = locationState.from;
      const target =
        isSafeInternalPath(rawFrom) && rawFrom !== '/login' && rawFrom !== '/register'
          ? rawFrom
          : '/';
      navigate(target, { replace: true });
    } catch (rawError: unknown) {
      const apiError = parseApiError(rawError);
      if (apiError.isCanceled) {
        return;
      }
      if (apiError.errorCode === 'INVALID_CREDENTIALS') {
        setFormError({ message: 'Invalid email or password.', traceId: apiError.traceId });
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
          Sign in to DocuMind AI
        </h1>
        <p className="mt-1 text-sm text-slate-600">
          Access your documents and cited conversations.
        </p>
      </div>

      <Card>
        <CardContent>
          <form onSubmit={(e) => void handleSubmit(e)} noValidate className="space-y-4">
            {activeNotice && (
              <Alert variant={activeNotice.variant} onDismiss={dismissActiveNotice}>
                {activeNotice.message}
              </Alert>
            )}

            {formError && (
              <Alert variant="error" traceId={formError.traceId}>
                {formError.message}
              </Alert>
            )}

            <div>
              <label htmlFor="login-email" className="block text-sm font-medium text-slate-700">
                Email address
              </label>
              <input
                id="login-email"
                name="email"
                type="email"
                autoComplete="email"
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                aria-invalid={Boolean(fieldErrors.email)}
                aria-describedby={fieldErrors.email ? 'login-email-error' : undefined}
                disabled={submitting}
                className="mt-1 block w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm text-slate-900 shadow-sm focus:border-indigo-600 focus:outline-2 focus:outline-offset-0 focus:outline-indigo-600 disabled:bg-slate-100"
              />
              {fieldErrors.email && (
                <p id="login-email-error" className="mt-1 text-xs text-rose-700">
                  {fieldErrors.email}
                </p>
              )}
            </div>

            <div>
              <label htmlFor="login-password" className="block text-sm font-medium text-slate-700">
                Password
              </label>
              <input
                id="login-password"
                name="password"
                type="password"
                autoComplete="current-password"
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                aria-invalid={Boolean(fieldErrors.password)}
                aria-describedby={fieldErrors.password ? 'login-password-error' : undefined}
                disabled={submitting}
                className="mt-1 block w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm text-slate-900 shadow-sm focus:border-indigo-600 focus:outline-2 focus:outline-offset-0 focus:outline-indigo-600 disabled:bg-slate-100"
              />
              {fieldErrors.password && (
                <p id="login-password-error" className="mt-1 text-xs text-rose-700">
                  {fieldErrors.password}
                </p>
              )}
            </div>

            <Button type="submit" loading={submitting} className="w-full">
              Sign in
            </Button>
          </form>
        </CardContent>
      </Card>

      <p className="mt-6 text-center text-sm text-slate-600">
        New to DocuMind AI?{' '}
        <Link
          to="/register"
          className="rounded font-medium text-indigo-600 hover:text-indigo-700 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
        >
          Create an account
        </Link>
      </p>
    </main>
  );
}
