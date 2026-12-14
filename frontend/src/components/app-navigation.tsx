import { NavLink, useLocation } from 'react-router';

type Props = {
  creator: boolean;
  admin: boolean;
  moderator: boolean;
  onNavigate?: () => void;
};

export function AppNavigation({
  creator,
  admin,
  moderator,
  onNavigate,
}: Props) {
  const { pathname } = useLocation();
  const inAccountSettings =
    /^\/settings\/(profile|privacy|security|sessions|notifications|account)(\/|$)/.test(
      pathname,
    );
  return (
    <div className="workspace-links">
      <nav aria-label="Account navigation">
        <p aria-hidden="true">Explore</p>
        <NavLink to="/dashboard" onClick={onNavigate}>
          Dashboard
        </NavLink>
        <NavLink to="/feed" onClick={onNavigate}>
          Following feed
        </NavLink>
        <NavLink to="/discover/creators" onClick={onNavigate}>
          Discover creators
        </NavLink>
        <NavLink to="/discover" end onClick={onNavigate}>
          Discover people
        </NavLink>
        <NavLink to="/following" onClick={onNavigate}>
          Following
        </NavLink>
        <NavLink to="/saved" onClick={onNavigate}>
          Saved posts
        </NavLink>
      </nav>
      <nav aria-label="Creator navigation">
        <p aria-hidden="true">Creator workspace</p>
        {creator ? (
          <>
            <NavLink to="/studio" end onClick={onNavigate}>
              Creator Studio
            </NavLink>
            <NavLink to="/studio/preview" onClick={onNavigate}>
              My creator page
            </NavLink>
          </>
        ) : (
          <NavLink to="/become-a-creator" onClick={onNavigate}>
            Become a creator
          </NavLink>
        )}
      </nav>
      <nav aria-label="Settings navigation">
        <p aria-hidden="true">Your account</p>
        <NavLink to="/profile" onClick={onNavigate}>
          My profile
        </NavLink>
        <NavLink to="/settings/memberships" onClick={onNavigate}>
          My memberships
        </NavLink>
        <NavLink to="/settings/payments" onClick={onNavigate}>
          Payment history
        </NavLink>
        <NavLink to="/notifications" onClick={onNavigate}>
          Notifications
        </NavLink>
        <NavLink to="/reports" onClick={onNavigate}>
          My reports
        </NavLink>
        <details
          className="workspace-settings"
          open={inAccountSettings || undefined}
        >
          <summary>Account settings</summary>
          <div className="workspace-settings-links">
            <NavLink to="/settings/profile" onClick={onNavigate}>
              Profile settings
            </NavLink>
            <NavLink to="/settings/privacy" onClick={onNavigate}>
              Privacy settings
            </NavLink>
            <NavLink to="/settings/security" onClick={onNavigate}>
              Security settings
            </NavLink>
            <NavLink to="/settings/sessions" onClick={onNavigate}>
              Active sessions
            </NavLink>
            <NavLink to="/settings/notifications" onClick={onNavigate}>
              Notification settings
            </NavLink>
            <NavLink to="/settings/account" onClick={onNavigate}>
              Account management
            </NavLink>
          </div>
        </details>
      </nav>
      {(admin || moderator) && (
        <nav aria-label="Staff navigation">
          <p aria-hidden="true">Staff</p>
          {admin && (
            <>
              <NavLink to="/admin" end onClick={onNavigate}>
                Administration
              </NavLink>
              <NavLink to="/admin/users" onClick={onNavigate}>
                User management
              </NavLink>
              <NavLink to="/admin/audit-logs" onClick={onNavigate}>
                Audit logs
              </NavLink>
              <NavLink to="/admin/finance" onClick={onNavigate}>
                Financial overview
              </NavLink>
            </>
          )}
          {moderator && (
            <>
              <NavLink
                to="/moderation"
                end={pathname.startsWith('/moderation/cases')}
                onClick={onNavigate}
              >
                Account moderation
              </NavLink>
              <NavLink to="/moderation/cases" onClick={onNavigate}>
                Moderation cases
              </NavLink>
            </>
          )}
        </nav>
      )}
    </div>
  );
}
