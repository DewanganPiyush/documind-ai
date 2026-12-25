import {
  FileText,
  History,
  LayoutDashboard,
  LogOut,
  Menu,
  MessageSquare,
  User,
  X,
} from 'lucide-react';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { NavLink, Outlet } from 'react-router';
import type { UserSummary } from '../../types';

interface NavItem {
  readonly to: string;
  readonly label: string;
  readonly icon: typeof LayoutDashboard;
  readonly end?: boolean;
}

const NAV_ITEMS: readonly NavItem[] = [
  { to: '/', label: 'Dashboard', icon: LayoutDashboard, end: true },
  { to: '/documents', label: 'Documents', icon: FileText },
  { to: '/chat', label: 'Chat', icon: MessageSquare },
  { to: '/conversations', label: 'Conversations', icon: History },
  { to: '/profile', label: 'Profile', icon: User },
];

export interface AppShellProps {
  readonly user?: UserSummary | null;
  readonly onLogout?: () => void;
  readonly children?: ReactNode;
}

function SidebarContent({
  user,
  onLogout,
  onNavigate,
}: {
  readonly user?: UserSummary | null;
  readonly onLogout?: () => void;
  readonly onNavigate?: () => void;
}) {
  return (
    <div className="flex h-full flex-col bg-white">
      <div className="flex h-16 shrink-0 items-center gap-2.5 border-b border-slate-200 px-5">
        <span className="flex size-8 items-center justify-center rounded-lg bg-indigo-600 text-white shadow-sm">
          <FileText aria-hidden="true" className="size-4" />
        </span>
        <span className="text-base font-semibold tracking-tight text-slate-900">DocuMind AI</span>
      </div>

      <nav aria-label="Main navigation" className="flex-1 space-y-1 overflow-y-auto px-3 py-4">
        {NAV_ITEMS.map(({ to, label, icon: Icon, end }) => (
          <NavLink
            key={to}
            to={to}
            end={end}
            onClick={onNavigate}
            className={({ isActive }) =>
              `flex items-center gap-3 rounded-lg px-3 py-2 text-sm font-medium transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600 ${
                isActive
                  ? 'bg-indigo-50 text-indigo-700'
                  : 'text-slate-600 hover:bg-slate-100 hover:text-slate-900'
              }`
            }
          >
            <Icon aria-hidden="true" className="size-4 shrink-0" />
            <span>{label}</span>
          </NavLink>
        ))}
      </nav>

      {(user || onLogout) && (
        <div className="border-t border-slate-200 p-3">
          {user && (
            <div className="mb-2 px-2">
              <p className="truncate text-sm font-medium text-slate-900">{user.fullName}</p>
              <p className="truncate text-xs text-slate-500">{user.email}</p>
            </div>
          )}
          {onLogout && (
            <button
              type="button"
              onClick={() => {
                onNavigate?.();
                onLogout();
              }}
              className="flex w-full items-center gap-2 rounded-lg px-3 py-2 text-sm font-medium text-slate-600 transition-colors hover:bg-slate-100 hover:text-slate-900 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
            >
              <LogOut aria-hidden="true" className="size-4 shrink-0" />
              <span>Sign out</span>
            </button>
          )}
        </div>
      )}
    </div>
  );
}

/** Responsive application shell: fixed left rail on desktop, accessible slide-over drawer on mobile. */
export function AppShell({ user, onLogout, children }: AppShellProps) {
  const [drawerOpen, setDrawerOpen] = useState(false);
  const openButtonRef = useRef<HTMLButtonElement>(null);
  const closeButtonRef = useRef<HTMLButtonElement>(null);
  const restoreFocusOnCloseRef = useRef(true);

  const closeDrawer = (restoreFocus: boolean) => {
    restoreFocusOnCloseRef.current = restoreFocus;
    setDrawerOpen(false);
  };

  useEffect(() => {
    if (!drawerOpen) {
      return;
    }
    closeButtonRef.current?.focus();
    const triggerButton = openButtonRef.current;

    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        restoreFocusOnCloseRef.current = true;
        setDrawerOpen(false);
      }
    };
    window.addEventListener('keydown', handleKeyDown);
    return () => {
      window.removeEventListener('keydown', handleKeyDown);
      if (restoreFocusOnCloseRef.current && triggerButton?.isConnected) {
        triggerButton.focus();
      }
    };
  }, [drawerOpen]);

  return (
    <div className="min-h-screen overflow-x-clip bg-slate-50 text-slate-900">
      <a
        href="#main-content"
        className="sr-only focus:not-sr-only focus:fixed focus:top-3 focus:left-3 focus:z-50 focus:rounded-lg focus:bg-indigo-600 focus:px-4 focus:py-2 focus:text-sm focus:font-medium focus:text-white focus:shadow-lg"
      >
        Skip to main content
      </a>

      {/* Desktop fixed navigation rail */}
      <aside className="hidden border-r border-slate-200 lg:fixed lg:inset-y-0 lg:left-0 lg:flex lg:w-60 lg:flex-col">
        <SidebarContent user={user} onLogout={onLogout} />
      </aside>

      {/* Mobile sticky top header */}
      <header className="sticky top-0 z-30 flex h-14 items-center justify-between border-b border-slate-200 bg-white px-4 lg:hidden">
        <div className="flex items-center gap-2">
          <span className="flex size-7 items-center justify-center rounded-lg bg-indigo-600 text-white">
            <FileText aria-hidden="true" className="size-4" />
          </span>
          <span className="text-sm font-semibold tracking-tight text-slate-900">DocuMind AI</span>
        </div>
        <button
          ref={openButtonRef}
          type="button"
          onClick={() => {
            restoreFocusOnCloseRef.current = true;
            setDrawerOpen(true);
          }}
          aria-label="Open navigation menu"
          aria-expanded={drawerOpen}
          aria-controls="mobile-navigation-drawer"
          className="rounded-lg p-2 text-slate-600 hover:bg-slate-100 hover:text-slate-900 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
        >
          <Menu aria-hidden="true" className="size-5" />
        </button>
      </header>

      {/* Mobile slide-over drawer */}
      {drawerOpen && (
        <div className="fixed inset-0 z-40 flex lg:hidden" role="presentation">
          <div
            aria-hidden="true"
            className="fixed inset-0 bg-slate-900/50"
            onClick={() => closeDrawer(true)}
          />
          <aside
            id="mobile-navigation-drawer"
            role="dialog"
            aria-modal="true"
            aria-label="Navigation"
            className="relative z-10 flex w-64 max-w-[85vw] flex-col shadow-xl"
          >
            <button
              ref={closeButtonRef}
              type="button"
              onClick={() => closeDrawer(true)}
              aria-label="Close navigation menu"
              className="absolute top-3 right-3 rounded-lg p-1.5 text-slate-500 hover:bg-slate-100 hover:text-slate-900 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600"
            >
              <X aria-hidden="true" className="size-5" />
            </button>
            <SidebarContent
              user={user}
              onLogout={onLogout}
              onNavigate={() => closeDrawer(false)}
            />
          </aside>
        </div>
      )}

      {/* Main content area */}
      <main id="main-content" className="lg:pl-60">
        {children ?? <Outlet />}
      </main>
    </div>
  );
}
