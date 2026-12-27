import { useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { api } from '../../api/client';
import { authorizeDownload } from '../../api/download';
import Button, { buttonClass, IconButton, LinkButton } from '../../components/Button';
import ClientSetup from '../../components/ClientSetup';
import ConfirmDialog from '../../components/ConfirmDialog';
import CopyButton from '../../components/CopyButton';
import { Field, Select } from '../../components/Field';
import FormatBadge from '../../components/FormatBadge';
import Icon from '../../components/Icon';
import Loadable from '../../components/Loadable';
import LoadingSpinner from '../../components/LoadingSpinner';
import Page, { Card, Fact, Facts } from '../../components/Page';
import { useToast } from '../../components/Toast';
import { useRepositoryAccess } from '../../lib/access';
import { componentGuides, type SetupContext } from '../../lib/clientSetup';
import { errorMessage, fileName, formatBytes, formatCount, formatDateTime } from '../../lib/format';
import { componentName, componentVersion, groupsWith, groupTerm, kindOf } from '../../lib/formats';
import { useLoad } from '../../lib/useLoad';
import { useSetupContext } from '../../lib/useSetupContext';
import type { Asset, Component, Repository } from '../../types/api';

/**
 * This page is the ordinary user's: finding a component, copying how to use it and downloading
 * its files is what a read-only account is for. Only the two destructive controls depend on
 * more; see `useRepositoryAccess`.
 */
export default function ComponentDetailPage() {
  const { repositoryName = '', componentId = '' } = useParams<{ repositoryName: string; componentId: string }>();
  const navigate = useNavigate();
  const { showToast } = useToast();
  const component = useLoad(() => api.get<Component>(`/components/${componentId}`), [componentId]);
  const repositories = useLoad(() => api.get<Repository[]>('/repositories'), []);
  const accessTo = useRepositoryAccess();
  const [deleting, setDeleting] = useState<'component' | Asset | null>(null);

  const data = component.data;
  const all = Array.isArray(repositories.data) ? repositories.data : [];
  const own = data && all.find((repository) => repository.name === data.repository);
  const canDelete = accessTo(own ?? { type: 'hosted' }).deleteArtifacts;
  const title = data ? `${componentName(data)} ${componentVersion(data)}`.trim() : 'Component';
  const isDocker = data?.format === 'docker';
  const browsePath = `/browse/${encodeURIComponent(repositoryName)}`;

  async function handleDelete() {
    if (!data || !deleting) return;
    const isComponent = deleting === 'component';
    try {
      await api.delete(isComponent ? `/components/${data.id}` : `/assets/${deleting.id}`);
    } catch (error) {
      showToast('error', errorMessage(error, 'It could not be deleted.'));
      return;
    }
    setDeleting(null);
    if (isComponent) {
      showToast('success', `${title} deleted`);
      navigate(browsePath, { replace: true });
    } else {
      showToast('success', `${fileName(deleting.path)} deleted`);
      await component.reload();
    }
  }

  return (
    <Page
      title={title}
      badges={data && <FormatBadge format={data.format} />}
      back={{ to: browsePath, label: repositoryName }}
      actions={
        data && (
          <>
            {componentVersion(data) && (
              <LinkButton to={`${browsePath}?q=${encodeURIComponent(componentName(data))}`}>
                {isDocker ? 'All tags' : 'All versions'}
              </LinkButton>
            )}
            {canDelete && (
              <Button variant="danger" onClick={() => setDeleting('component')}>
                {isDocker ? 'Delete tag' : 'Delete component'}
              </Button>
            )}
          </>
        )
      }
    >
      <Loadable source={component} what="the component">
        {(loaded) => (
          <div className="space-y-4">
            <div className="grid items-start gap-4 xl:grid-cols-[minmax(0,3fr)_minmax(0,2fr)]">
              {/* Not before it is known which groups there are: the best address would change under the mouse. */}
              {repositories.loading ? (
                <Card title="Use this component">
                  <LoadingSpinner message="Loading the setup" />
                </Card>
              ) : (
                <UsageCard component={loaded} own={own ?? null} browsed={repositoryName} repositories={all} />
              )}
              <Card title="Overview">
                <Facts>
                  <Fact label={isDocker ? 'Image' : 'Name'}>{loaded.name}</Fact>
                  {loaded.group && <Fact label={groupTerm(loaded.format)}>{loaded.group}</Fact>}
                  {loaded.format !== 'raw' && (
                    <Fact label={isDocker ? 'Tag' : 'Version'}>
                      <span className="break-all">{loaded.version || '–'}</span>
                    </Fact>
                  )}
                  <Fact label="Repository">
                    <Link
                      to={`/admin/repositories/${loaded.repository}`}
                      className="font-medium text-blue-700 hover:underline"
                    >
                      {loaded.repository}
                    </Link>
                  </Fact>
                  <Fact label="Size">
                    {formatBytes(loaded.assets.reduce((sum, asset) => sum + asset.fileSize, 0))} in{' '}
                    {formatCount(loaded.assets.length, 'file')}
                  </Fact>
                </Facts>
              </Card>
            </div>
            <FilesCard component={loaded} onDelete={canDelete && !isDocker ? setDeleting : undefined} />
          </div>
        )}
      </Loadable>

      {/* Confirmation: neither can be restored, and builds of other people may depend on it. */}
      {data && deleting && (
        <ConfirmDialog
          open
          title={
            deleting === 'component'
              ? `Delete ${isDocker ? 'tag' : 'component'} ${title}?`
              : `Delete file ${fileName(deleting.path)}?`
          }
          message={
            deleting === 'component' ? (
              <p>
                {isDocker
                  ? 'The tag can no longer be pulled. Layers stay until the cleanup of unused files, because other tags may need them.'
                  : `${formatCount(data.assets.length, 'file')} will be deleted with it.`}{' '}
                This cannot be undone.
              </p>
            ) : (
              <p>The rest of the component stays. This cannot be undone.</p>
            )
          }
          confirmLabel={deleting !== 'component' ? 'Delete file' : isDocker ? 'Delete tag' : 'Delete component'}
          cancelLabel="Keep it"
          onConfirm={handleDelete}
          onCancel={() => setDeleting(null)}
        />
      )}
    </Page>
  );
}

/**
 * The repositories a client can get the component from, the best first: a group usually has the
 * dependencies of the component as well.
 */
function sourcesOf(own: Repository, browsed: string, repositories: Repository[], context: SetupContext): Repository[] {
  const groups = groupsWith(own.name, repositories).filter((group) => group.online);
  const rank = (repository: Repository) => {
    if (own.format === 'docker') return context.docker?.name === repository.name ? 0 : 1;
    if (kindOf(repository) === 'group') return repository.name === browsed ? 0 : 1;
    return 2;
  };
  return [...groups, own].sort((a, b) => rank(a) - rank(b));
}

function UsageCard({
  component,
  own,
  browsed,
  repositories,
}: {
  component: Component;
  own: Repository | null;
  browsed: string;
  repositories: Repository[];
}) {
  const context = useSetupContext(component.format === 'docker');
  const [choice, setChoice] = useState('');
  // Without the repository its address is still known, just not whether a group contains it.
  const repository: Repository = own ?? {
    name: component.repository,
    format: component.format,
    type: 'HOSTED',
    url: `/repository/${component.repository}`,
    online: true,
    attributes: {},
    componentCount: 0,
    assetCount: 0,
    totalSize: 0,
  };
  const sources = sourcesOf(repository, browsed, repositories, context);
  const via = sources.find((source) => source.name === choice) ?? sources[0];
  const guides = componentGuides(component, via, context);
  if (guides.length === 0) return null;
  return (
    <Card title={component.format === 'raw' ? 'Download' : component.format === 'docker' ? 'Pull this image' : 'Use this component'}>
      {sources.length > 1 && component.format !== 'docker' && (
        <Field label="Get it from" className="mb-4 max-w-md">
          {(field) => (
            <Select {...field} value={via.name} onChange={(event) => setChoice(event.target.value)}>
              {sources.map((source) => (
                <option key={source.name} value={source.name}>
                  {source.name} ({kindOf(source)})
                </option>
              ))}
            </Select>
          )}
        </Field>
      )}
      <ClientSetup guides={guides} label="Tool" />
    </Card>
  );
}

const HEADER = 'whitespace-nowrap border-b border-gray-200 bg-gray-50 px-3 py-2 text-left text-xs font-semibold text-gray-600';

function FilesCard({ component, onDelete }: { component: Component; onDelete?: (asset: Asset) => void }) {
  const isDocker = component.format === 'docker';
  const directories = new Set(component.assets.map((asset) => asset.path.slice(0, asset.path.lastIndexOf('/') + 1)));
  const directory = !isDocker && directories.size === 1 ? [...directories][0] : '';
  return (
    <Card
      title={isDocker ? 'Manifest and layers' : `Files (${component.assets.length})`}
      description={directory || undefined}
      padded={false}
    >
      {component.assets.length === 0 ? (
        <p className="p-4 text-sm text-gray-700">
          This component has no files. They were deleted, or an upload was not completed.
        </p>
      ) : (
        <div className="relative overflow-x-auto">
          <table className="w-full text-sm">
            <thead>
              <tr>
                <th scope="col" className={HEADER}>
                  {isDocker ? 'Part' : 'File'}
                </th>
                <th scope="col" className={`${HEADER} text-right`}>
                  Size
                </th>
                <th scope="col" className={HEADER}>
                  Checksums
                </th>
                <th scope="col" className={HEADER}>
                  Updated
                </th>
                {!isDocker && (
                  <th scope="col" className={HEADER}>
                    Last download
                  </th>
                )}
                <th scope="col" className={HEADER}>
                  <span className="sr-only">Actions</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {component.assets.map((asset, index) => (
                <tr key={asset.id} className="border-b border-gray-100 last:border-b-0">
                  <td className="min-w-52 px-3 py-2 font-medium text-gray-950">
                    {isDocker ? (
                      <>
                        {partOf(asset, index)}
                        <code className="ml-2 font-mono text-xs font-normal text-gray-600" title={fileName(asset.path)}>
                          {asset.checksumSha256 ? `sha256:${asset.checksumSha256.slice(0, 12)}` : fileName(asset.path)}
                        </code>
                      </>
                    ) : (
                      <span className="break-all">{asset.path.slice(directory.length)}</span>
                    )}
                  </td>
                  <td className="whitespace-nowrap px-3 py-2 text-right tabular-nums text-gray-700">
                    {formatBytes(asset.fileSize)}
                  </td>
                  <td className="px-3 py-2">
                    <Checksums asset={asset} />
                  </td>
                  <td className="whitespace-nowrap px-3 py-2 text-gray-600">{formatDateTime(asset.lastModified)}</td>
                  {!isDocker && (
                    <td className="whitespace-nowrap px-3 py-2 text-gray-600">
                      {asset.lastDownloaded ? formatDateTime(asset.lastDownloaded) : 'Never'}
                    </td>
                  )}
                  <td className="whitespace-nowrap px-3 py-2">
                    <span className="flex items-center justify-end gap-1">
                      <a
                        href={asset.downloadUrl}
                        download={isDocker ? undefined : ''}
                        onClick={authorizeDownload}
                        aria-label={`Download ${fileName(asset.path)}`}
                        className={buttonClass('secondary', 'sm')}
                      >
                        <Icon name="download" size={13} />
                        Download
                      </a>
                      {onDelete && (
                        <IconButton
                          label={`Delete ${fileName(asset.path)}`}
                          onClick={() => onDelete(asset)}
                          className="hover:text-red-700"
                        >
                          <Icon name="trash" size={15} />
                        </IconButton>
                      )}
                    </span>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </Card>
  );
}

/** The order is that of the manifest: itself, then the config, then the layers. */
function partOf(asset: Asset, index: number): string {
  if (index === 0) return 'Manifest';
  if (asset.path.includes('/manifests/')) return 'Platform manifest';
  return index === 1 ? 'Config' : `Layer ${index - 1}`;
}

function Checksums({ asset }: { asset: Asset }) {
  const checksums = [
    ['SHA-256', asset.checksumSha256],
    ['SHA-512', asset.checksumSha512],
    ['SHA-1', asset.checksumSha1],
    ['MD5', asset.checksumMd5],
  ].filter((entry): entry is [string, string] => !!entry[1]);
  if (checksums.length === 0) return <span className="text-gray-600">–</span>;
  return (
    <details className="text-xs">
      <summary className="cursor-pointer whitespace-nowrap text-gray-700 hover:text-gray-950">
        {checksums.map(([name]) => name).join(', ')}
      </summary>
      <dl className="mt-1.5 space-y-1">
        {checksums.map(([name, value]) => (
          <div key={name} className="flex items-start gap-2">
            <dt className="w-14 shrink-0 pt-1 text-gray-600">{name}</dt>
            <dd className="flex min-w-0 items-start gap-1">
              <code className="break-all pt-1 font-mono text-gray-800">{value}</code>
              <CopyButton text={value} what={`${name} of ${fileName(asset.path)}`} />
            </dd>
          </div>
        ))}
      </dl>
    </details>
  );
}
