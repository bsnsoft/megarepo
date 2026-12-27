import type { ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { componentPath } from '../../components/ComponentTable';
import CopyButton from '../../components/CopyButton';
import ErrorState from '../../components/ErrorState';
import LoadingSpinner from '../../components/LoadingSpinner';
import PagedFooter from '../../components/PagedFooter';
import { pullCommand, type SetupContext } from '../../lib/clientSetup';
import { formatDateTime, formatRelative } from '../../lib/format';
import { componentName, kindOf } from '../../lib/formats';
import type { Pages } from '../../lib/usePages';
import type { Component, Repository } from '../../types/api';

interface Image {
  name: string;
  tags: Component[];
}

/** The server sorts by name, so the tags of an image follow each other, also across pages. */
export function imagesOf(components: Component[]): Image[] {
  const images: Image[] = [];
  for (const component of components) {
    const name = componentName(component);
    const last = images[images.length - 1];
    if (last?.name === name) last.tags.push(component);
    else images.push({ name, tags: [component] });
  }
  return images;
}

const HEADER = 'border-b border-gray-200 bg-gray-50 px-3 py-2 text-left text-xs font-semibold text-gray-600';

/** Images with their tags. Layers and sizes are on the page of the tag. */
export default function DockerBrowseView({
  pages,
  repository,
  context,
  empty,
}: {
  pages: Pages<Component>;
  repository: Repository;
  context: SetupContext;
  empty: ReactNode;
}) {
  if (pages.error) {
    return <ErrorState title="Failed to load images" message={pages.error} onRetry={() => void pages.reload()} />;
  }
  if (!pages.items) {
    return (
      <div className="py-14">
        <LoadingSpinner message="Loading images" />
      </div>
    );
  }
  if (pages.items.length === 0) return empty;

  const isGroup = kindOf(repository) === 'group';
  return (
    <div aria-busy={pages.loading} className={pages.loading ? 'opacity-50 transition-opacity' : ''}>
      <div className="relative overflow-x-auto">
        <table className="w-full text-sm">
          <thead>
            <tr>
              <th scope="col" className={HEADER}>
                Tag
              </th>
              <th scope="col" className={HEADER}>
                Digest
              </th>
              {isGroup && (
                <th scope="col" className={HEADER}>
                  Repository
                </th>
              )}
              <th scope="col" className={HEADER}>
                Pushed
              </th>
            </tr>
          </thead>
          {imagesOf(pages.items).map((image) => (
            <tbody key={image.name}>
              <tr>
                <th
                  scope="rowgroup"
                  colSpan={isGroup ? 4 : 3}
                  className="border-b border-gray-100 bg-white px-3 pb-1.5 pt-3 text-left text-sm font-semibold normal-case tracking-normal text-gray-950"
                >
                  <span className="break-all">{image.name}</span>
                </th>
              </tr>
              {image.tags.map((tag) => (
                <TagRow
                  key={tag.id}
                  tag={tag}
                  repository={repository}
                  isGroup={isGroup}
                  command={pullCommand(tag, repository, context)}
                />
              ))}
            </tbody>
          ))}
        </table>
      </div>
      <PagedFooter pages={pages} noun="tags" />
    </div>
  );
}

function TagRow({
  tag,
  repository,
  isGroup,
  command,
}: {
  tag: Component;
  repository: Repository;
  isGroup: boolean;
  command: string | null;
}) {
  const manifest = tag.assets[0];
  const digest = manifest?.checksumSha256 ? `sha256:${manifest.checksumSha256}` : null;
  return (
    <tr className="border-b border-gray-100 last:border-b-0">
      <td className="py-1.5 pl-6 pr-3">
        <span className="inline-flex items-center gap-1">
          <Link
            to={componentPath(tag, repository.name)}
            className="break-all font-mono text-[13px] font-medium text-blue-700 hover:underline"
          >
            {tag.version}
          </Link>
          {command && <CopyButton text={command} what={`pull command for ${componentName(tag)}:${tag.version}`} />}
        </span>
      </td>
      <td className="whitespace-nowrap px-3 py-1.5">
        {digest ? (
          <span className="inline-flex items-center gap-1">
            <code className="font-mono text-xs text-gray-700" title={digest}>
              {digest.slice(0, 19)}
            </code>
            <CopyButton text={digest} what="digest" />
          </span>
        ) : (
          <span className="text-gray-600">Manifest is missing</span>
        )}
      </td>
      {isGroup && <td className="px-3 py-1.5 text-gray-700">{tag.repository}</td>}
      <td className="whitespace-nowrap px-3 py-1.5 text-gray-600" title={formatDateTime(manifest?.lastModified)}>
        {formatRelative(manifest?.lastModified)}
      </td>
    </tr>
  );
}
