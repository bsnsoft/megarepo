import { useOwnPermissions } from '../auth/useOwnPermissions';
import { LinkButton } from './Button';
import EmptyState from './EmptyState';

/** Nothing for accounts that may not create one. */
export default function CreateRepositoryButton() {
  const { createRepositories } = useOwnPermissions();
  return (
    createRepositories && (
      <LinkButton to="/admin/repositories/create" variant="primary">
        Create Repository
      </LinkButton>
    )
  );
}

/** An empty list means something else to an account that may not see or create any. */
export function NoRepositories() {
  const { createRepositories } = useOwnPermissions();
  return createRepositories ? (
    <EmptyState
      title="No repositories yet"
      description="A hosted repository stores your own artifacts, a proxy caches those of others, and a group makes several available at one address."
      action={<CreateRepositoryButton />}
    />
  ) : (
    <EmptyState
      title="No repositories for you yet"
      description="None of your roles lets you see a repository. Ask an administrator for access."
    />
  );
}
