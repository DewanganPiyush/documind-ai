import { Navigate, Outlet } from 'react-router';
import { Spinner } from '../components/ui';
import { useAuth } from '../hooks/useAuth';

export function PublicOnlyRoute() {
  const { status, bootstrapError } = useAuth();

  if (status === 'loading' && !bootstrapError) {
    return (
      <main className="flex min-h-screen items-center justify-center bg-slate-50 px-4">
        <Spinner size="lg" label="Checking session…" />
      </main>
    );
  }

  if (status === 'authenticated') {
    return <Navigate to="/" replace />;
  }

  return <Outlet />;
}
