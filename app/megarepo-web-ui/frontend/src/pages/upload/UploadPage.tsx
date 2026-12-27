import { useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { api } from '../../api/client';
import { LinkButton } from '../../components/Button';
import ClientSetup from '../../components/ClientSetup';
import CreateRepositoryButton from '../../components/CreateRepositoryButton';
import EmptyState from '../../components/EmptyState';
import { Field, Select } from '../../components/Field';
import Loadable from '../../components/Loadable';
import Notice from '../../components/Notice';
import Page, { Card } from '../../components/Page';
import { useRepositoryAccess } from '../../lib/access';
import { publishGuides } from '../../lib/clientSetup';
import { FORMATS, formatLabel, kindOf } from '../../lib/formats';
import { useLoad } from '../../lib/useLoad';
import { useSetupContext } from '../../lib/useSetupContext';
import type { Repository } from '../../types/api';
import MavenUpload from './MavenUpload';
import PackageUpload from './PackageUpload';

const LAST_REPOSITORY = 'megarepo.upload.repository';

/** Something that has arrived, with the way to it. */
export interface Uploaded {
  name: string;
  repository: string;
  componentId?: string | null;
}

export default function UploadPage() {
  const repositories = useLoad(() => api.get<Repository[]>('/repositories'), []);
  const accessTo = useRepositoryAccess();
  return (
    <Page
      narrow
      title="Upload"
      description="For single files. Builds publish with the tools of their format, see the repository."
    >
      <Loadable source={repositories} what="repositories">
        {(all) => {
          const targets = all
            .filter((repository) => accessTo(repository).upload)
            .sort((a, b) => a.name.localeCompare(b.name));
          return targets.length > 0 ? (
            <Upload targets={targets} />
          ) : (
            <Card>
              {all.some((repository) => kindOf(repository) === 'hosted') ? (
                <EmptyState
                  title="No repository to upload to"
                  description="None of your roles allows you to upload. Ask an administrator for the permission “Add”."
                />
              ) : (
                <EmptyState
                  title="No hosted repositories"
                  description="Files can only be uploaded to hosted repositories, and there is none yet."
                  action={<CreateRepositoryButton />}
                />
              )}
            </Card>
          );
        }}
      </Loadable>
    </Page>
  );
}

function Upload({ targets }: { targets: Repository[] }) {
  const [params, setParams] = useSearchParams();
  const requested = params.get('repository');
  const find = (name: string | null) => targets.find((target) => target.name === name);
  const repository =
    find(requested) ??
    find(localStorage.getItem(LAST_REPOSITORY)) ??
    targets.find((target) => target.online && target.format !== 'docker') ??
    targets[0];
  const [uploaded, setUploaded] = useState<Uploaded[]>([]);
  const context = useSetupContext(repository.format === 'docker');

  function handleUploaded(results: Uploaded[]) {
    localStorage.setItem(LAST_REPOSITORY, repository.name);
    setUploaded(results);
  }

  return (
    <div className="space-y-4">
      {requested && !find(requested) && (
        <Notice tone="warning">
          {requested} takes no uploads from you: it is not a hosted repository, your roles do not allow it, or it does
          not exist. {repository.name} is selected instead.
        </Notice>
      )}
      {uploaded.length > 0 && (
        <Notice tone="success" title={uploaded.length === 1 ? 'Uploaded' : `${uploaded.length} files uploaded`}>
          <ul>
            {uploaded.map((item) => (
              <li key={`${item.repository}/${item.name}`}>
                <Link
                  className="font-medium text-blue-700 underline"
                  to={`/browse/${encodeURIComponent(item.repository)}${item.componentId ? `/components/${item.componentId}` : ''}`}
                >
                  {item.name}
                </Link>{' '}
                in {item.repository}
              </li>
            ))}
          </ul>
        </Notice>
      )}
      <Card>
        <div className="space-y-5">
          <Field label="Repository" className="max-w-md">
            {(field) => (
              <Select
                {...field}
                value={repository.name}
                onChange={(event) => setParams({ repository: event.target.value }, { replace: true })}
              >
                {FORMATS.map((format) => {
                  const options = targets.filter((target) => target.format === format.value);
                  return (
                    options.length > 0 && (
                      <optgroup key={format.value} label={format.label}>
                        {options.map((target) => (
                          <option key={target.name} value={target.name}>
                            {target.name}
                            {target.online ? '' : ' (offline)'}
                          </option>
                        ))}
                      </optgroup>
                    )
                  );
                })}
              </Select>
            )}
          </Field>
          {repository.format === 'docker' ? (
            <div className="space-y-3">
              <p className="text-sm text-gray-700">
                An image consists of many files that belong together, so only a Docker client can upload it.
              </p>
              <ClientSetup guides={publishGuides(repository, context)} label="Tool" />
            </div>
          ) : !repository.online ? (
            <Notice
              tone="warning"
              title={`${repository.name} is offline`}
              action={<LinkButton to={`/admin/repositories/${repository.name}`}>Repository details</LinkButton>}
            >
              It takes no uploads until it is online again.
            </Notice>
          ) : repository.format === 'maven2' ? (
            <MavenUpload key={repository.name} repository={repository} onUploaded={handleUploaded} />
          ) : (
            <PackageUpload key={repository.name} repository={repository} onUploaded={handleUploaded} />
          )}
        </div>
      </Card>
      {repository.format !== 'docker' && (
        <details className="rounded-lg border border-gray-200 bg-white">
          <summary className="cursor-pointer px-4 py-2.5 text-sm font-medium text-gray-800">
            Publish with {formatLabel(repository.format)} tools instead
          </summary>
          <div className="border-t border-gray-200 p-4">
            <ClientSetup guides={publishGuides(repository, context)} label="Tool" />
          </div>
        </details>
      )}
    </div>
  );
}
