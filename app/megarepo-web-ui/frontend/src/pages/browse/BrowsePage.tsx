import { api } from '../../api/client';
import { LinkButton } from '../../components/Button';
import DataTable from '../../components/DataTable';
import EmptyState from '../../components/EmptyState';
import Loadable from '../../components/Loadable';
import Page, { Card } from '../../components/Page';
import { useLoad } from '../../lib/useLoad';
import type { Repository } from '../../types/api';
import { REPOSITORY_COLUMNS } from './repositoryColumns';

export default function BrowsePage() {
  const repositories = useLoad(() => api.get<Repository[]>('/repositories'), []);
  return (
    <Page title="Browse" description="Choose a repository to see what is in it, or search all of them at the top.">
      <Card padded={false}>
        <Loadable source={repositories} what="repositories">
          {(data) => (
            <DataTable
              columns={REPOSITORY_COLUMNS}
              data={data}
              keyField="name"
              defaultSortKey="name"
              rowHref={(repository) => `/browse/${encodeURIComponent(repository.name)}`}
              searchPlaceholder="Filter by name or format"
              emptyMessage={
                <EmptyState
                  title="No repositories yet"
                  description="Create a repository to store or fetch artifacts."
                  action={
                    <LinkButton to="/admin/repositories/create" variant="primary">
                      Create Repository
                    </LinkButton>
                  }
                />
              }
            />
          )}
        </Loadable>
      </Card>
    </Page>
  );
}
