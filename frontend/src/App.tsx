import { FileText } from 'lucide-react';
import { Link, Route, Routes } from 'react-router';

/**
 * Phase 2 scaffold. The real pages (login, dashboard, documents, chat, history, profile) arrive in Phase 4.
 */
function SetupPage() {
  return (
    <main className="mx-auto flex min-h-screen max-w-2xl flex-col items-center justify-center gap-6 px-6 text-center">
      <span className="flex size-14 items-center justify-center rounded-2xl bg-indigo-600 text-white shadow-lg">
        <FileText aria-hidden="true" className="size-7" />
      </span>
      <h1 className="text-3xl font-semibold tracking-tight">DocuMind AI</h1>
      <p className="text-slate-600">
        Ask questions about your PDF documents and get answers with page-level citations.
      </p>
      <p className="rounded-full bg-amber-100 px-4 py-1 text-sm font-medium text-amber-800">
        Project setup complete. The application pages arrive in Phase 4.
      </p>
    </main>
  );
}

function NotFoundPage() {
  return (
    <main className="mx-auto flex min-h-screen max-w-2xl flex-col items-center justify-center gap-4 px-6">
      <h1 className="text-2xl font-semibold">Page not found</h1>
      <Link className="text-indigo-600 underline" to="/">
        Back to start
      </Link>
    </main>
  );
}

export default function App() {
  return (
    <Routes>
      <Route path="/" element={<SetupPage />} />
      <Route path="*" element={<NotFoundPage />} />
    </Routes>
  );
}
