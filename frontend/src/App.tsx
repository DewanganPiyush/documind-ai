import { lazy, Suspense } from 'react';
import { Route, Routes } from 'react-router';
import { ProtectedRoute } from './auth/ProtectedRoute';
import { PublicOnlyRoute } from './auth/PublicOnlyRoute';
import { AppShell } from './components/layout/AppShell';
import { ErrorBoundary, Spinner } from './components/ui';
import { useAuth } from './hooks/useAuth';
import { ConversationsPage } from './pages/ConversationsPage';
import { DashboardPage } from './pages/DashboardPage';
import { DocumentDetailPage } from './pages/DocumentDetailPage';
import { DocumentsPage } from './pages/DocumentsPage';
import { DocumentUploadPage } from './pages/DocumentUploadPage';
import { LoginPage } from './pages/LoginPage';
import { NotFoundPage } from './pages/NotFoundPage';
import { ProfilePage } from './pages/ProfilePage';
import { RegisterPage } from './pages/RegisterPage';

const ChatPage = lazy(() =>
  import('./pages/ChatPage').then((module) => ({ default: module.ChatPage })),
);

function RouteFallback() {
  return (
    <div className="flex min-h-[50vh] items-center justify-center p-6">
      <Spinner size="lg" label="Loading page…" />
    </div>
  );
}

function AuthenticatedAppShell() {
  const { user, logout } = useAuth();
  return <AppShell user={user} onLogout={() => void logout()} />;
}

export default function App() {
  return (
    <ErrorBoundary>
      <Routes>
        <Route element={<PublicOnlyRoute />}>
          <Route path="/login" element={<LoginPage />} />
          <Route path="/register" element={<RegisterPage />} />
        </Route>

        <Route element={<ProtectedRoute />}>
          <Route element={<AuthenticatedAppShell />}>
            <Route path="/" element={<DashboardPage />} />
            <Route path="/documents" element={<DocumentsPage />} />
            <Route path="/documents/upload" element={<DocumentUploadPage />} />
            <Route path="/documents/:documentId" element={<DocumentDetailPage />} />
            <Route
              path="/chat"
              element={
                <Suspense fallback={<RouteFallback />}>
                  <ChatPage />
                </Suspense>
              }
            />
            <Route
              path="/chat/:conversationId"
              element={
                <Suspense fallback={<RouteFallback />}>
                  <ChatPage />
                </Suspense>
              }
            />
            <Route path="/conversations" element={<ConversationsPage />} />
            <Route path="/profile" element={<ProfilePage />} />
          </Route>
        </Route>

        <Route path="*" element={<NotFoundPage />} />
      </Routes>
    </ErrorBoundary>
  );
}
