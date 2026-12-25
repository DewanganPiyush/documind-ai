import { render, type RenderOptions } from '@testing-library/react';
import type { ReactElement, ReactNode } from 'react';
import { MemoryRouter } from 'react-router';
import { vi } from 'vitest';
import { AuthContext, type AuthContextValue } from '../auth/authContextValue';
import { AuthProvider } from '../auth/AuthContext';
import { ToastProvider } from '../components/ui';

export function createMockAuthContext(
  overrides: Partial<AuthContextValue> = {},
): AuthContextValue {
  return {
    status: 'unauthenticated',
    user: null,
    bootstrapError: null,
    sessionNotice: null,
    clearSessionNotice: vi.fn(),
    retryBootstrap: vi.fn(),
    login: vi.fn(),
    register: vi.fn(),
    logout: vi.fn().mockResolvedValue(undefined),
    refreshUser: vi.fn(),
    changePassword: vi.fn().mockResolvedValue(undefined),
    ...overrides,
  };
}

export interface RenderWithProvidersOptions extends Omit<RenderOptions, 'wrapper'> {
  readonly initialEntries?: readonly string[];
  readonly authValue?: Partial<AuthContextValue>;
}

export function renderWithProviders(
  ui: ReactElement,
  { initialEntries = ['/'], authValue, ...options }: RenderWithProvidersOptions = {},
) {
  function Wrapper({ children }: { readonly children: ReactNode }) {
    return (
      <MemoryRouter initialEntries={[...initialEntries]}>
        <ToastProvider>
          {authValue ? (
            <AuthContext.Provider value={createMockAuthContext(authValue)}>
              {children}
            </AuthContext.Provider>
          ) : (
            <AuthProvider>{children}</AuthProvider>
          )}
        </ToastProvider>
      </MemoryRouter>
    );
  }

  return render(ui, { wrapper: Wrapper, ...options });
}
