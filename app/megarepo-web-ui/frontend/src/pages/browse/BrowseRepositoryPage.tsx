import { useState } from 'react';
import { useParams } from 'react-router-dom';
import { api } from '../../api/client';
import Button, { LinkButton } from '../../components/Button';
import ClientSetup from '../../components/ClientSetup';
import ComponentResults from '../../components/ComponentResults';
import EmptyState from '../../components/EmptyState';
import FormatBadge from '../../components/FormatBadge';
import Loadable from '../../components/Loadable';
import Notice from '../../components/Notice';
import Page, { Card } from '../../components/Page';
import SearchInput from '../../components/SearchInput';
import TypeBadge from '../../components/TypeBadge';
import { useRepositoryAccess } from '../../lib/access';
import { installGuides, publishGuides } from '../../lib/clientSetup';
import { kindOf } from '../../lib/formats';
import { useLoad } from '../../lib/useLoad';
import { usePages } from '../../lib/usePages';
import { useQueryFilter } from '../../lib/useQueryFilter';
import { useSetupContext } from '../../lib/useSetupContext';
import type { Component, Repository } from '../../types/api';
import DockerBrowseView from './DockerBrowseView';

export default function BrowseRepositoryPage() {
  const { repositoryName = '' } = useParams<{ repositoryName: string }>();
  const repository = useLoad(
    () => api.get<Repository>(`/repositories/${encodeURIComponent(repositoryName)}`),
    [repositoryName],
  );
  const accessTo = useRepositoryAccess();
  const [showSetup, setShowSetup] = useState(false);
  const data = repository.data;

  return (
    <Page
      title={repositoryName}
      badges={
        data && (
          <>
            <FormatBadge format={data.format} />
            <TypeBadge type={data.type} />
          </>
        )
      }
      back={{ to: '/browse', label: 'Browse' }}
      actions={
        data && (
          <>
            <Button aria-expanded={showSetup} onClick={() => setShowSetup(!showSetup)}>
              {showSetup ? 'Hide setup' : 'How to use it'}
            </Button>
            {accessTo(data).upload && data.format !== 'docker' && (
              <LinkButton to={`/upload?repository=${encodeURIComponent(data.name)}`}>Upload</LinkButton>
            )}
            <LinkButton to={`/admin/repositories/${data.name}`}>Repository details</LinkButton>
          </>
        )
      }
    >
      <Loadable source={repository} what="the repository">
        {(loaded) => (
          <div className="space-y-4">
            {!loaded.online && (
              <Notice tone="warning" title="This repository is offline">
                It can be browsed here, but it answers no client until it is online again.
              </Notice>
            )}
            {showSetup && <Setup repository={loaded} />}
            <Content key={loaded.name} repository={loaded} />
          </div>
        )}
      </Loadable>
    </Page>
  );
}

function Setup({ repository }: { repository: Repository }) {
  const context = useSetupContext(repository.format === 'docker');
  const publish = publishGuides(repository, context);
  return (
    <div className="grid items-start gap-4 xl:grid-cols-2">
      <Card title="Use this repository">
        <ClientSetup guides={installGuides(repository, context)} label="Tool" />
      </Card>
      {publish.length > 0 && (
        <Card title="Publish to this repository">
          <ClientSetup guides={publish} label="Tool" />
        </Card>
      )}
    </div>
  );
}

function Content({ repository }: { repository: Repository }) {
  const [text, setText, query] = useQueryFilter('q');
  const pages = usePages<Component>(
    `/search?repository=${encodeURIComponent(repository.name)}${query ? `&q=${encodeURIComponent(query)}` : ''}`,
  );
  const context = useSetupContext(repository.format === 'docker');
  const kind = kindOf(repository);
  const isDocker = repository.format === 'docker';
  const empty = query ? (
    <EmptyState
      title={isDocker ? 'No image matches' : 'No component matches'}
      description={`Nothing in ${repository.name} contains "${query}".`}
      action={<Button onClick={() => setText('')}>Clear filter</Button>}
    />
  ) : kind === 'hosted' ? (
    <div className="p-4">
      <h2 className="mb-1 text-sm font-semibold text-gray-900">This repository is empty</h2>
      <p className="mb-4 text-sm text-gray-600">This is how to publish the first {isDocker ? 'image' : 'component'}:</p>
      <ClientSetup guides={publishGuides(repository, context)} label="Tool" />
    </div>
  ) : (
    <EmptyState
      title={kind === 'proxy' ? 'Nothing has been fetched yet' : 'The members of this group are empty'}
      description={
        kind === 'proxy'
          ? 'A proxy only shows what it has cached. Everything else in the upstream can be used all the same.'
          : 'A group shows what is stored in its members.'
      }
    />
  );

  return (
    <Card padded={false}>
      <div className="border-b border-gray-200 px-3 py-2.5">
        <SearchInput
          label={isDocker ? 'Filter by image or tag' : 'Filter by name, group or version'}
          className="w-full sm:w-96"
          value={text}
          onChange={(event) => setText(event.target.value)}
        />
      </div>
      {isDocker ? (
        <DockerBrowseView pages={pages} repository={repository} context={context} empty={empty} />
      ) : (
        <ComponentResults
          pages={pages}
          repository={repository.name}
          showRepository={kind === 'group'}
          empty={empty}
        />
      )}
    </Card>
  );
}
