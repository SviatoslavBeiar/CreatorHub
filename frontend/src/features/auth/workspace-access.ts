import type { GlobalRole } from './auth-api';
import type { AuthState } from './auth-store';

export type Workspace = 'admin' | 'moderation';

function hasWorkspaceRole(roles: readonly GlobalRole[], workspace: Workspace) {
  return (
    roles.includes('ADMIN') ||
    (workspace === 'moderation' && roles.includes('MODERATOR'))
  );
}

export function canAccessWorkspace(state: AuthState, workspace: Workspace) {
  return (
    state.status === 'authenticated' &&
    hasWorkspaceRole(state.user.roles, workspace) &&
    !state.deniedWorkspaces?.includes(workspace)
  );
}
