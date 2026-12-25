import { Navigate, Outlet, useLocation } from 'react-router';
import { getUserFriendlyErrorMessage } from '../api/errors';
import { Alert, Button, Card, CardContent, Spinner } from '../components/ui';
import { useAuth } from '../hooks/useAuth';
import { isSafeInternalPath } from '../utils/validation';

export function ProtectedRoute() {
  const { status, bootstrapError, retryBootstrap, logout } = useAuth();
  const location = useLocation();

  if (bootstrapError) {
    return (
      <main className="mx-auto flex min-h-screen max-w-md flex-col items-center justify-center px-4 py-12">
        <Card className="w-full">
          <CardContent className="space-y-4">
            <h1 className="text-xl font-semibold tracking-tight text-slate-900">
              Unable to verify your session
            </h1>
            <Alert variant="error" traceId={bootstrapError.traceId}>
              {getUserFriendlyErrorMessage(bootstrapError)}
            </Alert>
            <p className="text-sm text-slate-600">
              Your session token has been kept safely. Retry once your connection is restored, or
              sign out to return to the login screen.
            </p>
            <div className="flex flex-wrap gap-2">
              <Button onClick={retryBootstrap}>Retry connection</Button>
              <Button variant="secondary" onClick={() => void logout()}>
                Sign out
              </Button>
            </div>
          </CardContent>
        </Card>
      </main>
    );
  }

  if (status === 'loading') {
    return (
      <main className="flex min-h-screen items-center justify-center bg-slate-50 px-4">
        <div className="flex flex-col items-center gap-3">
          <Spinner size="lg" label="Checking session…" />
          <p className="text-sm text-slate-600">Checking your session…</p>
        </div>
      </main>
    );
  }

  if (status !== 'authenticated') {
    const candidate = `${location.pathname}${location.search}`;
    const safeFrom =
      isSafeInternalPath(candidate) && candidate !== '/login' && candidate !== '/register'
        ? candidate
        : undefined;
    return <Navigate to="/login" replace state={safeFrom ? { from: safeFrom } : undefined} />;
  }

  return <Outlet />;
}
