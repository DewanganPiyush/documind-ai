import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/errors';
import { AuthContext } from '../auth/authContextValue';
import { createMockAuthContext } from '../test/testUtils';
import { RegisterPage } from './RegisterPage';

function LoginTargetProbe() {
  const location = useLocation();
  const state = location.state as { prefillEmail?: string; notice?: string } | null;
  return (
    <div>
      <span>{state?.notice}</span>
      <span>{state?.prefillEmail}</span>
    </div>
  );
}

function renderRegister(register = vi.fn()) {
  const auth = createMockAuthContext({ register });
  render(
    <MemoryRouter initialEntries={['/register']}>
      <AuthContext.Provider value={auth}>
        <Routes>
          <Route path="/register" element={<RegisterPage />} />
          <Route path="/login" element={<LoginTargetProbe />} />
        </Routes>
      </AuthContext.Provider>
    </MemoryRouter>,
  );
  return { register, auth };
}

describe('RegisterPage', () => {
  it('registers successfully and redirects to /login with prefilled email and no auto-login', async () => {
    const register = vi.fn().mockResolvedValue({
      id: 'u1',
      fullName: 'Jane Doe',
      email: 'jane@example.com',
      role: 'USER',
      createdAt: '2026-12-25T18:00:00Z',
    });
    const { auth } = renderRegister(register);

    fireEvent.change(screen.getByLabelText('Full name'), { target: { value: 'Jane Doe' } });
    fireEvent.change(screen.getByLabelText('Email address'), {
      target: { value: 'jane@example.com' },
    });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'Str0ngPass!' } });
    fireEvent.change(screen.getByLabelText('Confirm password'), {
      target: { value: 'Str0ngPass!' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Create account' }));

    await waitFor(() =>
      expect(screen.getByText('Account created. Please sign in.')).toBeInTheDocument(),
    );
    expect(screen.getByText('jane@example.com')).toBeInTheDocument();
    expect(auth.login).not.toHaveBeenCalled();
  });

  it('validates password rules (72-byte limit, letter/digit) and confirmation mismatch client-side', () => {
    const { register } = renderRegister();

    fireEvent.change(screen.getByLabelText('Full name'), { target: { value: 'Jane Doe' } });
    fireEvent.change(screen.getByLabelText('Email address'), {
      target: { value: 'jane@example.com' },
    });
    fireEvent.change(screen.getByLabelText('Password'), {
      target: { value: `a1b${'€'.repeat(24)}` },
    });
    fireEvent.change(screen.getByLabelText('Confirm password'), { target: { value: 'mismatch' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create account' }));

    expect(screen.getByText(/at most 72 bytes in UTF-8/i)).toBeInTheDocument();
    expect(screen.getByText('Passwords do not match.')).toBeInTheDocument();
    expect(register).not.toHaveBeenCalled();
  });

  it('shows EMAIL_ALREADY_EXISTS and server field errors inline', async () => {
    const register = vi
      .fn()
      .mockRejectedValueOnce(
        new ApiError({
          status: 409,
          errorCode: 'EMAIL_ALREADY_EXISTS',
          title: 'Conflict',
          detail: 'Email exists',
        }),
      )
      .mockRejectedValueOnce(
        new ApiError({
          status: 400,
          errorCode: 'VALIDATION_FAILED',
          title: 'Bad Request',
          detail: 'Validation failed',
          fieldErrors: [{ field: 'fullName', message: 'size must be between 2 and 100' }],
        }),
      );

    renderRegister(register);

    fireEvent.change(screen.getByLabelText('Full name'), { target: { value: 'Jane Doe' } });
    fireEvent.change(screen.getByLabelText('Email address'), {
      target: { value: 'jane@example.com' },
    });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'Str0ngPass!' } });
    fireEvent.change(screen.getByLabelText('Confirm password'), {
      target: { value: 'Str0ngPass!' },
    });

    fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
    expect(await screen.findByText('An account with this email already exists.')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
    expect(await screen.findByText('size must be between 2 and 100')).toBeInTheDocument();
  });
});
