import { Route, Routes } from 'react-router';
import { AppShell } from './components/layout/AppShell';
import { Card, CardContent, ErrorBoundary } from './components/ui';
import { NotFoundPage } from './pages/NotFoundPage';

interface RoutePlaceholderProps {
  readonly title: string;
  readonly description: string;
}

/** Minimal route placeholder replaced by real feature pages in Checkpoints 2–4. */
function RoutePlaceholder({ title, description }: RoutePlaceholderProps) {
  return (
    <div className="mx-auto max-w-4xl px-4 py-8 sm:px-6 lg:px-8">
      <h1 className="text-2xl font-semibold tracking-tight text-slate-900">{title}</h1>
      <Card className="mt-6">
        <CardContent>
          <p className="text-sm text-slate-600">{description}</p>
        </CardContent>
      </Card>
    </div>
  );
}

export default function App() {
  return (
    <ErrorBoundary>
      <Routes>
        <Route
          path="/login"
          element={
            <main className="mx-auto flex min-h-screen max-w-md flex-col justify-center px-4 py-12">
              <h1 className="text-2xl font-semibold tracking-tight text-slate-900">Sign in</h1>
              <Card className="mt-6">
                <CardContent>
                  <p className="text-sm text-slate-600">
                    Authentication screens arrive in Phase 4 Checkpoint 2.
                  </p>
                </CardContent>
              </Card>
            </main>
          }
        />
        <Route
          path="/register"
          element={
            <main className="mx-auto flex min-h-screen max-w-md flex-col justify-center px-4 py-12">
              <h1 className="text-2xl font-semibold tracking-tight text-slate-900">Create account</h1>
              <Card className="mt-6">
                <CardContent>
                  <p className="text-sm text-slate-600">
                    Registration arrives in Phase 4 Checkpoint 2.
                  </p>
                </CardContent>
              </Card>
            </main>
          }
        />

        <Route element={<AppShell />}>
          <Route
            path="/"
            element={
              <RoutePlaceholder
                title="Dashboard"
                description="Overview metrics and recent conversations arrive in Phase 4 Checkpoint 3."
              />
            }
          />
          <Route
            path="/documents"
            element={
              <RoutePlaceholder
                title="Documents"
                description="Document listing, status polling, reprocessing, and deletion arrive in Phase 4 Checkpoint 3."
              />
            }
          />
          <Route
            path="/documents/upload"
            element={
              <RoutePlaceholder
                title="Upload PDF"
                description="PDF upload with validation and progress tracking arrives in Phase 4 Checkpoint 3."
              />
            }
          />
          <Route
            path="/documents/:documentId"
            element={
              <RoutePlaceholder
                title="Document Details"
                description="Document metadata and status tracking arrive in Phase 4 Checkpoint 3."
              />
            }
          />
          <Route
            path="/chat"
            element={
              <RoutePlaceholder
                title="Chat"
                description="AI document chat arrives in Phase 4 Checkpoint 4."
              />
            }
          />
          <Route
            path="/chat/:conversationId"
            element={
              <RoutePlaceholder
                title="Chat"
                description="Conversation history and cited answers arrive in Phase 4 Checkpoint 4."
              />
            }
          />
          <Route
            path="/conversations"
            element={
              <RoutePlaceholder
                title="Conversations"
                description="Conversation history management arrives in Phase 4 Checkpoint 4."
              />
            }
          />
          <Route
            path="/profile"
            element={
              <RoutePlaceholder
                title="Profile"
                description="Account details, password change, and logout arrive in Phase 4 Checkpoint 2."
              />
            }
          />
        </Route>

        <Route path="*" element={<NotFoundPage />} />
      </Routes>
    </ErrorBoundary>
  );
}
