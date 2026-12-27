import type { Asset, Component, Repository, TaskXO } from '../types/api';

export function repository(name: string, format: string, type: string, attributes: Record<string, unknown> = {}): Repository {
  return {
    name,
    format,
    type: type.toUpperCase(),
    url: `/repository/${name}`,
    online: true,
    blobStoreName: 'default',
    attributes,
    componentCount: 2,
    assetCount: 4,
    totalSize: 2048,
  };
}

export function group(name: string, format: string, memberNames: string[], more: Record<string, unknown> = {}): Repository {
  return repository(name, format, 'group', { group: { memberNames, ...more } });
}

export function asset(path: string, more: Partial<Asset> = {}): Asset {
  return {
    id: path,
    downloadUrl: `/repository/any/${path}`,
    path,
    repository: 'any',
    format: 'any',
    checksumMd5: null,
    checksumSha1: null,
    checksumSha256: null,
    checksumSha512: null,
    contentType: 'application/octet-stream',
    lastModified: '2026-08-01T09:00:00Z',
    lastDownloaded: null,
    fileSize: 1024,
    ...more,
  };
}

export function component(format: string, coordinates: string, assets: Asset[] = [], more: Partial<Component> = {}): Component {
  const [groupName, name, version] = coordinates.split('|');
  return { id: coordinates, repository: `${format}-hosted`, format, group: groupName, name, version, assets, ...more };
}

export function task(more: Partial<TaskXO> = {}): TaskXO {
  return {
    id: 't1',
    name: 'Nightly',
    type: 'repository.cleanup',
    cronExpression: '0 0 1 * * ?',
    config: {},
    enabled: true,
    currentState: 'WAITING',
    lastRun: null,
    lastRunResult: null,
    nextRun: null,
    message: null,
    ...more,
  };
}
