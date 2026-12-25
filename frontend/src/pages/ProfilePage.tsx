import { LogOut } from 'lucide-react';
import { useEffect, useRef, useState, type FormEvent } from 'react';
import { getUserFriendlyErrorMessage, parseApiError, toFieldErrorMap } from '../api/errors';
import { PasswordChecklist } from '../components/auth/PasswordChecklist';
import { Alert, Badge, Button, Card, CardContent, CardHeader, Spinner } from '../components/ui';
import { useAuth } from '../hooks/useAuth';
import type { UserProfile } from '../types';
import { formatDateTime } from '../utils/format';
import { passwordsMatchAfterNfc, validatePassword } from '../utils/validation';

export function ProfilePage() {
  const { user, refreshUser, changePassword, logout } = useAuth();

  const [profile, setProfile] = useState<UserProfile | null>(null);
  const [loadingProfile, setLoadingProfile] = useState(true);
  const [profileError, setProfileError] = useState<{ message: string; traceId?: string } | null>(
    null,
  );
  const [reloadCounter, setReloadCounter] = useState(0);

  const [currentPassword, setCurrentPassword] = useState('');
  const [newPassword, setNewPassword] = useState('');
  const [confirmNewPassword, setConfirmNewPassword] = useState('');
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [passwordError, setPasswordError] = useState<{ message: string; traceId?: string } | null>(
    null,
  );
  const [submittingPassword, setSubmittingPassword] = useState(false);
  const [loggingOut, setLoggingOut] = useState(false);

  const submittingPasswordRef = useRef(false);
  const loggingOutRef = useRef(false);
  const newPasswordValidation = validatePassword(newPassword);

  useEffect(() => {
    let active = true;
    const controller = new AbortController();

    void refreshUser(controller.signal)
      .then((loaded) => {
        if (!active) {
          return;
        }
        setProfile(loaded);
        setProfileError(null);
        setLoadingProfile(false);
      })
      .catch((rawError: unknown) => {
        if (!active) {
          return;
        }
        const apiError = parseApiError(rawError);
        if (apiError.isCanceled) {
          return;
        }
        setProfileError({
          message: getUserFriendlyErrorMessage(apiError),
          traceId: apiError.traceId,
        });
        setLoadingProfile(false);
      });

    return () => {
      active = false;
      controller.abort();
    };
  }, [refreshUser, reloadCounter]);

  function handleRetryProfile() {
    setLoadingProfile(true);
    setProfileError(null);
    setReloadCounter((count) => count + 1);
  }

  async function handleChangePassword(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (submittingPasswordRef.current) {
      return;
    }

    const nextFieldErrors: Record<string, string> = {};
    if (currentPassword.length === 0) {
      nextFieldErrors.currentPassword = 'Current password is required.';
    }
    if (!newPasswordValidation.valid) {
      nextFieldErrors.newPassword = newPasswordValidation.errors[0];
    } else if (
      currentPassword.length > 0 &&
      passwordsMatchAfterNfc(newPassword, currentPassword)
    ) {
      nextFieldErrors.newPassword = 'New password must be different from your current password.';
    }
    if (confirmNewPassword !== newPassword) {
      nextFieldErrors.confirmNewPassword = 'Passwords do not match.';
    }

    setFieldErrors(nextFieldErrors);
    setPasswordError(null);

    if (Object.keys(nextFieldErrors).length > 0) {
      return;
    }

    submittingPasswordRef.current = true;
    setSubmittingPassword(true);
    try {
      await changePassword({ currentPassword, newPassword });
    } catch (rawError: unknown) {
      const apiError = parseApiError(rawError);
      if (apiError.isCanceled) {
        return;
      }
      if (apiError.errorCode === 'CURRENT_PASSWORD_INCORRECT') {
        setFieldErrors({ currentPassword: 'The current password is incorrect.' });
        return;
      }
      const mappedFields = toFieldErrorMap(apiError);
      setFieldErrors(mappedFields);
      if (Object.keys(mappedFields).length === 0) {
        setPasswordError({
          message: getUserFriendlyErrorMessage(apiError),
          traceId: apiError.traceId,
        });
      }
    } finally {
      submittingPasswordRef.current = false;
      setSubmittingPassword(false);
    }
  }

  async function handleLogout() {
    if (loggingOutRef.current) {
      return;
    }
    loggingOutRef.current = true;
    setLoggingOut(true);
    try {
      await logout();
    } finally {
      loggingOutRef.current = false;
      setLoggingOut(false);
    }
  }

  const displayedUser = profile ?? user;

  return (
    <div className="mx-auto max-w-3xl space-y-6 px-4 py-8 sm:px-6 lg:px-8">
      <div>
        <h1 className="text-2xl font-semibold tracking-tight text-slate-900">Profile</h1>
        <p className="mt-1 text-sm text-slate-600">
          Manage your account details, password, and active session.
        </p>
      </div>

      <Card>
        <CardHeader
          title="Account information"
          description="Your identity and membership details."
        />
        <CardContent>
          {loadingProfile ? (
            <div className="flex items-center gap-2 py-4 text-sm text-slate-600">
              <Spinner label="Loading profile…" />
              <span>Loading profile…</span>
            </div>
          ) : profileError ? (
            <Alert
              variant="error"
              traceId={profileError.traceId}
              action={
                <Button variant="secondary" size="sm" onClick={handleRetryProfile}>
                  Retry
                </Button>
              }
            >
              {profileError.message}
            </Alert>
          ) : (
            displayedUser && (
              <dl className="grid gap-4 sm:grid-cols-2">
                <div>
                  <dt className="text-xs font-medium tracking-wide text-slate-500 uppercase">
                    Full name
                  </dt>
                  <dd className="mt-1 text-sm font-medium text-slate-900">
                    {displayedUser.fullName}
                  </dd>
                </div>
                <div>
                  <dt className="text-xs font-medium tracking-wide text-slate-500 uppercase">
                    Email address
                  </dt>
                  <dd className="mt-1 text-sm font-medium text-slate-900">{displayedUser.email}</dd>
                </div>
                <div>
                  <dt className="text-xs font-medium tracking-wide text-slate-500 uppercase">
                    Role
                  </dt>
                  <dd className="mt-1">
                    <Badge variant={displayedUser.role === 'ADMIN' ? 'info' : 'neutral'}>
                      {displayedUser.role}
                    </Badge>
                  </dd>
                </div>
                <div>
                  <dt className="text-xs font-medium tracking-wide text-slate-500 uppercase">
                    Member since
                  </dt>
                  <dd className="mt-1 text-sm text-slate-900">
                    {formatDateTime(profile?.createdAt ?? displayedUser.createdAt)}
                  </dd>
                </div>
              </dl>
            )
          )}
        </CardContent>
      </Card>

      <Card>
        <CardHeader
          title="Change password"
          description="Changing your password immediately signs you out and invalidates all active tokens."
        />
        <CardContent>
          <form onSubmit={(e) => void handleChangePassword(e)} noValidate className="space-y-4">
            {passwordError && (
              <Alert variant="error" traceId={passwordError.traceId}>
                {passwordError.message}
              </Alert>
            )}

            <div>
              <label
                htmlFor="profile-current-password"
                className="block text-sm font-medium text-slate-700"
              >
                Current password
              </label>
              <input
                id="profile-current-password"
                name="currentPassword"
                type="password"
                autoComplete="current-password"
                value={currentPassword}
                onChange={(e) => setCurrentPassword(e.target.value)}
                aria-invalid={Boolean(fieldErrors.currentPassword)}
                aria-describedby={
                  fieldErrors.currentPassword ? 'profile-current-password-error' : undefined
                }
                disabled={submittingPassword}
                className="mt-1 block w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm text-slate-900 shadow-sm focus:border-indigo-600 focus:outline-2 focus:outline-offset-0 focus:outline-indigo-600 disabled:bg-slate-100"
              />
              {fieldErrors.currentPassword && (
                <p id="profile-current-password-error" className="mt-1 text-xs text-rose-700">
                  {fieldErrors.currentPassword}
                </p>
              )}
            </div>

            <div>
              <label
                htmlFor="profile-new-password"
                className="block text-sm font-medium text-slate-700"
              >
                New password
              </label>
              <input
                id="profile-new-password"
                name="newPassword"
                type="password"
                autoComplete="new-password"
                value={newPassword}
                onChange={(e) => setNewPassword(e.target.value)}
                aria-invalid={Boolean(fieldErrors.newPassword)}
                aria-describedby={
                  fieldErrors.newPassword
                    ? 'profile-new-password-error profile-new-password-rules'
                    : 'profile-new-password-rules'
                }
                disabled={submittingPassword}
                className="mt-1 block w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm text-slate-900 shadow-sm focus:border-indigo-600 focus:outline-2 focus:outline-offset-0 focus:outline-indigo-600 disabled:bg-slate-100"
              />
              {fieldErrors.newPassword && (
                <p id="profile-new-password-error" className="mt-1 text-xs text-rose-700">
                  {fieldErrors.newPassword}
                </p>
              )}
              <PasswordChecklist id="profile-new-password-rules" validation={newPasswordValidation} />
            </div>

            <div>
              <label
                htmlFor="profile-confirm-password"
                className="block text-sm font-medium text-slate-700"
              >
                Confirm new password
              </label>
              <input
                id="profile-confirm-password"
                name="confirmNewPassword"
                type="password"
                autoComplete="new-password"
                value={confirmNewPassword}
                onChange={(e) => setConfirmNewPassword(e.target.value)}
                aria-invalid={Boolean(fieldErrors.confirmNewPassword)}
                aria-describedby={
                  fieldErrors.confirmNewPassword ? 'profile-confirm-password-error' : undefined
                }
                disabled={submittingPassword}
                className="mt-1 block w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm text-slate-900 shadow-sm focus:border-indigo-600 focus:outline-2 focus:outline-offset-0 focus:outline-indigo-600 disabled:bg-slate-100"
              />
              {fieldErrors.confirmNewPassword && (
                <p id="profile-confirm-password-error" className="mt-1 text-xs text-rose-700">
                  {fieldErrors.confirmNewPassword}
                </p>
              )}
            </div>

            <Button type="submit" loading={submittingPassword}>
              Update password
            </Button>
          </form>
        </CardContent>
      </Card>

      <Card>
        <CardHeader
          title="Session"
          description="Signing out revokes every active access token issued for your account."
        />
        <CardContent>
          <Button variant="secondary" loading={loggingOut} onClick={() => void handleLogout()}>
            <LogOut aria-hidden="true" className="size-4" />
            Sign out
          </Button>
        </CardContent>
      </Card>
    </div>
  );
}
