import { useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { api } from '../../api/client';
import { useAuth } from '../../auth/AuthContext';
import Button, { LinkButton } from '../../components/Button';
import ClientSetup from '../../components/ClientSetup';
import ConfirmDialog from '../../components/ConfirmDialog';
import CopyButton from '../../components/CopyButton';
import FormatBadge from '../../components/FormatBadge';
import Loadable from '../../components/Loadable';
import Notice from '../../components/Notice';
import Page, { Card, Fact, Facts } from '../../components/Page';
import StatusDot from '../../components/StatusDot';
import { useToast } from '../../components/Toast';
import TypeBadge from '../../components/TypeBadge';
import UpstreamState from '../../components/UpstreamState';
import { writePolicyLabel } from '../../components/WritePolicyField';
import { useRepositoryAccess, type RepositoryAccess } from '../../lib/access';
import { clientUrl, installGuides, publishGuides } from '../../lib/clientSetup';
import { errorMessage, formatBytes, formatCount } from '../../lib/format';
import { groupsWith, kindOf, membersOf } from '../../lib/formats';
import { useLoad } from '../../lib/useLoad';
import { useSetupContext } from '../../lib/useSetupContext';
import type { Repository, Upstream } from '../../types/api';
import { settingsOf, storedCredentialsOf } from './repositorySettings';

export default function RepositoryDetailPage() {
  const { name = '' } = useParams<{ name: string }>();
  const repository = useLoad(() => api.get<Repository>(`/repositories/${name}`), [name]);
  const accessTo = useRepositoryAccess();
  const [confirmDelete, setConfirmDelete] = useState(false);
  const data = repository.data;
  const access = data && accessTo(data);

  return (
    <Page
      title={name}
      badges={
        data && (
          <>
            <FormatBadge format={data.format} />
            <TypeBadge type={data.type} />
          </>
        )
      }
      back={{ to: '/admin/repositories', label: 'Repositories' }}
      actions={
        data && (
          <>
            <LinkButton to={`/browse/${data.name}`} variant="primary">
              Browse content
            </LinkButton>
            {access?.upload && data.format !== 'docker' && (
              <LinkButton to={`/upload?repository=${encodeURIComponent(data.name)}`}>Upload</LinkButton>
            )}
            {access?.edit && <LinkButton to={`/admin/repositories/${data.name}/edit`}>Edit</LinkButton>}
            {access?.delete && (
              <Button variant="danger" onClick={() => setConfirmDelete(true)}>
                Delete repository
              </Button>
            )}
          </>
        )
      }
    >
      <Loadable source={repository} what="the repository">
        {(loaded) => <Details repository={loaded} access={accessTo(loaded)} />}
      </Loadable>
      {data && confirmDelete && <DeleteDialog repository={data} onCancel={() => setConfirmDelete(false)} />}
    </Page>
  );
}

function Details({ repository, access }: { repository: Repository; access: RepositoryAccess }) {
  const { isAdmin } = useAuth();
  const context = useSetupContext(repository.format === 'docker');
  const kind = kindOf(repository);
  const mayPublish = kind === 'group' || access.upload;
  const publish = mayPublish ? publishGuides(repository, context) : [];
  const url = clientUrl(context.origin, repository);
  const settings = settingsOf(repository);
  const members = membersOf(repository);
  const { data } = useLoad(() => api.get<Repository[]>('/repositories'), []);
  const repositories = Array.isArray(data) ? data : null;
  const groups = kind === 'group' ? [] : groupsWith(repository.name, repositories ?? []);

  return (
    <div className="space-y-4">
      {!repository.online && (
        <Notice
          tone="warning"
          title="This repository is offline"
          action={access.edit && <LinkButton to={`/admin/repositories/${repository.name}/edit`}>Edit</LinkButton>}
        >
          It answers no requests, neither at its own address nor through a group.
        </Notice>
      )}
      <div className="grid items-start gap-4 xl:grid-cols-[minmax(0,1fr)_minmax(0,1fr)]">
        <div className="min-w-0 space-y-4">
          <Card title="Overview">
            <Facts>
              <Fact label="Address">
                <span className="flex items-center gap-1">
                  <code className="min-w-0 break-all font-mono text-xs">{url}</code>
                  <CopyButton text={url} what="address" />
                </span>
              </Fact>
              <Fact label="Status">
                <StatusDot
                  status={repository.online ? 'online' : 'offline'}
                  label={repository.online ? 'Online' : 'Offline'}
                />
              </Fact>
              {kind !== 'group' && (
                <Fact label="Content">
                  {formatCount(repository.componentCount, 'component')}, {formatCount(repository.assetCount, 'file')},{' '}
                  {formatBytes(repository.totalSize)}
                </Fact>
              )}
              {kind === 'hosted' && <Fact label="Write policy">{writePolicyLabel(settings.writePolicy)}</Fact>}
              {kind === 'group' && (
                <Fact label="Uploads">
                  {settings.writableMember ? (
                    <>
                      Go to <RepositoryLink name={settings.writableMember} />
                    </>
                  ) : (
                    'Refused'
                  )}
                </Fact>
              )}
              {/* Without an answer the line is left out. A wrong "none" would mislead. */}
              {kind !== 'group' && repositories && (
                <Fact label="In groups">
                  {groups.length === 0 ? 'None' : <RepositoryLinks names={groups.map((group) => group.name)} />}
                </Fact>
              )}
              {repository.blobStoreName && <Fact label="Blob store">{repository.blobStoreName}</Fact>}
            </Facts>
          </Card>
          {kind === 'proxy' && <UpstreamCard repository={repository} canCheck={isAdmin} />}
          {kind === 'group' && (
            <Card
              title={`Group Members (${members.length})`}
              description="Searched from top to bottom."
              padded={false}
              actions={
                access.edit && (
                  <LinkButton size="sm" to={`/admin/repositories/${repository.name}/edit`}>
                    Edit members
                  </LinkButton>
                )
              }
            >
              {members.length === 0 ? (
                <p className="p-4 text-sm text-gray-700">No members yet. An empty group delivers nothing.</p>
              ) : (
                <ol className="divide-y divide-gray-100">
                  {members.map((member, index) => (
                    <li key={member} className="flex gap-3 px-4 py-2 text-sm">
                      <span className="w-5 text-right tabular-nums text-gray-500">{index + 1}</span>
                      <RepositoryLink name={member} />
                    </li>
                  ))}
                </ol>
              )}
            </Card>
          )}
        </div>
        <div className="min-w-0 space-y-4">
          <Card title="Use this repository">
            {groups.length > 0 && (
              <p className="mb-3 text-sm text-gray-700">
                Most tools should use the group{' '}
                <RepositoryLinks names={groups.map((group) => group.name)} />: it has everything in here, and the rest of
                what a build needs.
              </p>
            )}
            <ClientSetup guides={installGuides(repository, context)} label="Tool" />
          </Card>
          {publish.length > 0 && (
            <Card title="Publish to this repository">
              <ClientSetup guides={publish} label="Tool" />
            </Card>
          )}
        </div>
      </div>
    </div>
  );
}

function RepositoryLink({ name }: { name: string }) {
  return (
    <Link to={`/admin/repositories/${name}`} className="font-medium text-blue-700 hover:underline">
      {name}
    </Link>
  );
}

function RepositoryLinks({ names }: { names: string[] }) {
  return names.map((name, index) => (
    <span key={name}>
      {index > 0 && ', '}
      <RepositoryLink name={name} />
    </span>
  ));
}

function UpstreamCard({ repository, canCheck }: { repository: Repository; canCheck: boolean }) {
  const settings = settingsOf(repository);
  const upstream = useLoad(
    async () =>
      canCheck
        ? ((await api.get<Upstream[]>('/admin/upstreams')).find((item) => item.repository === repository.name) ?? null)
        : null,
    [canCheck, repository.name],
  );
  const [checking, setChecking] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);

  async function check() {
    setChecking(true);
    setFailure(null);
    try {
      upstream.setData(await api.post<Upstream>(`/admin/upstreams/${repository.name}/check`));
    } catch (error) {
      setFailure(errorMessage(error, 'The upstream could not be checked.'));
    } finally {
      setChecking(false);
    }
  }

  return (
    <Card
      title="Upstream"
      actions={
        canCheck && (
          <Button size="sm" busy={checking} onClick={() => void check()}>
            {checking ? 'Checking' : 'Check now'}
          </Button>
        )
      }
    >
      <div className="space-y-3">
        {failure && <Notice tone="danger">{failure}</Notice>}
        {repository.upstreamOutage && upstream.data?.state !== 'OK' ? (
          <Notice tone="warning" title={`Upstream unavailable: ${repository.upstreamOutage}.`}>
            What is in the cache is still delivered, everything else fails. After a short pause the next request tries
            the upstream again.
          </Notice>
        ) : (
          upstream.data?.state === 'FAILING' && (
            <Notice tone="danger" title={`The upstream ${upstream.data.problem ?? 'does not work'}`}>
              What is in the cache is still delivered.
            </Notice>
          )
        )}
        <Facts>
          <Fact label="Remote URL">
            <span className="break-all">{settings.remoteUrl}</span>
          </Fact>
          {canCheck && upstream.data && (
            <Fact label="State">
              <UpstreamState upstream={upstream.data} />
            </Fact>
          )}
          <Fact label="Login">
            {settings.username
              ? `As ${settings.username}${storedCredentialsOf(repository).passwordStored ? '' : ', without a password'}`
              : 'None'}
          </Fact>
          {settings.routingRule && <Fact label="Routing rule">{settings.routingRule}</Fact>}
          <Fact label="Cache">
            Artifacts {settings.cacheTtlMinutes} min, metadata {settings.metadataCacheTtlMinutes} min
          </Fact>
        </Facts>
      </div>
    </Card>
  );
}

function DeleteDialog({ repository, onCancel }: { repository: Repository; onCancel: () => void }) {
  const navigate = useNavigate();
  const { showToast } = useToast();
  const { data: repositories } = useLoad(() => api.get<Repository[]>('/repositories'), []);
  const groups = Array.isArray(repositories) ? groupsWith(repository.name, repositories) : [];
  const isGroup = kindOf(repository) === 'group';
  const empty = isGroup || repository.assetCount === 0;

  async function handleDelete() {
    try {
      await api.delete(`/repositories/${repository.name}`);
      showToast('success', `Repository "${repository.name}" deleted`);
      navigate('/admin/repositories', { replace: true });
    } catch (error) {
      showToast('error', errorMessage(error, 'Failed to delete repository'));
    }
  }

  // Confirmation: the content cannot be restored, and builds of other people depend on it.
  return (
    <ConfirmDialog
      open
      title={`Delete repository ${repository.name}?`}
      message={
        <>
          {isGroup ? (
            <p>Its members and their content stay. Clients that use the address of the group will fail.</p>
          ) : (
            <p>
              {empty
                ? 'It is empty.'
                : `${formatCount(repository.componentCount, 'component')} with ${formatCount(repository.assetCount, 'file')} (${formatBytes(repository.totalSize)}) will be deleted with it. This cannot be undone.`}
            </p>
          )}
          {groups.length > 0 && (
            <p>
              It is a member of {groups.map((group) => group.name).join(', ')}, which will no longer deliver its
              content.
            </p>
          )}
        </>
      }
      phrase={empty ? undefined : repository.name}
      confirmLabel="Delete repository"
      cancelLabel="Keep repository"
      onConfirm={handleDelete}
      onCancel={onCancel}
    />
  );
}
