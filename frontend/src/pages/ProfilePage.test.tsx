import { fireEvent, screen, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/errors';
import { renderWithProviders } from '../test/testUtils';
import { ProfilePage } from './ProfilePage';

const PROFILE = {
  id: 'u1',
  fullName: 'Jane Doe',
  email: 'jane@example.com',
  role: 'USER' as const,
  createdAt: '2026-12-01T10:00:00Z',
};

describe('ProfilePage', () => {
  it('displays loaded profile details and handles load failure with retry', async () => {
    const refreshUser = vi
      .fn()
      .mockRejectedValueOnce(
        new ApiError({
          status: 500,
          errorCode: 'INTERNAL_ERROR',
          title: 'Server Error',
          detail: 'Could not load profile.',
          traceId: 'trace-p1',
        }),
      )
      .mockResolvedValueOnce(PROFILE);

    renderWithProviders(<ProfilePage />, {
      initialEntries: ['/profile'],
      authValue: { status: 'authenticated', user: PROFILE, refreshUser },
    });

    expect(await screen.findByText('Could not load profile.')).toBeInTheDocument();
    expect(screen.getByText('trace-p1')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('Jane Doe')).toBeInTheDocument();
    expect(screen.getByText('jane@example.com')).toBeInTheDocument();
    expect(screen.getByText('USER')).toBeInTheDocument();
  });

  it('validates new password rules including NFC same-as-current rejection', async () => {
    const changePassword = vi.fn();
    renderWithProviders(<ProfilePage />, {
      initialEntries: ['/profile'],
      authValue: {
        status: 'authenticated',
        user: PROFILE,
        refreshUser: vi.fn().mockResolvedValue(PROFILE),
        changePassword,
      },
    });

    await screen.findByText('Jane Doe');
    fireEvent.change(screen.getByLabelText('Current password'), {
      target: { value: 'caf\u00e91234' },
    });
    fireEvent.change(screen.getByLabelText('New password'), {
      target: { value: 'cafe\u03011234' },
    });
    fireEvent.change(screen.getByLabelText('Confirm new password'), {
      target: { value: 'cafe\u03011234' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Update password' }));

    expect(
      screen.getByText('New password must be different from your current password.'),
    ).toBeInTheDocument();
    expect(changePassword).not.toHaveBeenCalled();
  });

  it('handles 422 CURRENT_PASSWORD_INCORRECT, successful password change, and logout', async () => {
    const logout = vi.fn().mockResolvedValue(undefined);
    const changePassword = vi
      .fn()
      .mockRejectedValueOnce(
        new ApiError({
          status: 422,
          errorCode: 'CURRENT_PASSWORD_INCORRECT',
          title: 'Unprocessable Content',
          detail: 'The current password is incorrect',
        }),
      )
      .mockResolvedValueOnce(undefined);

    renderWithProviders(<ProfilePage />, {
      initialEntries: ['/profile'],
      authValue: {
        status: 'authenticated',
        user: PROFILE,
        refreshUser: vi.fn().mockResolvedValue(PROFILE),
        changePassword,
        logout,
      },
    });

    await screen.findByText('Jane Doe');
    fireEvent.change(screen.getByLabelText('Current password'), {
      target: { value: 'OldPass123' },
    });
    fireEvent.change(screen.getByLabelText('New password'), {
      target: { value: 'NewPass456' },
    });
    fireEvent.change(screen.getByLabelText('Confirm new password'), {
      target: { value: 'NewPass456' },
    });

    fireEvent.click(screen.getByRole('button', { name: 'Update password' }));
    expect(await screen.findByText('The current password is incorrect.')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Update password' }));
    await waitFor(() => expect(changePassword).toHaveBeenCalledTimes(2));

    fireEvent.click(screen.getByRole('button', { name: 'Sign out' }));
    await waitFor(() => expect(logout).toHaveBeenCalledTimes(1));
  });
});
