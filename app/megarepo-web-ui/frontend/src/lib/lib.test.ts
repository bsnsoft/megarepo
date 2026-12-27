import { afterEach, describe, expect, it, vi } from 'vitest';
import { mockFetch } from '../test/harness';
import { task } from '../test/fixtures';
import type { BlobStore } from '../types/api';
import { disksOf, levelOf } from './disks';
import { formatBytes, formatCount, formatRelative } from './format';
import { lazyPage } from './lazyPage';
import { checkMissingContent } from './missingContent';
import { describeSchedule, hasFailed } from './tasks';

const GB = 1024 ** 3;

describe('how things are written', () => {
  it('sizes', () => {
    expect([0, 512, 1536, 150 * 1024, null].map(formatBytes)).toEqual(['0 B', '512 B', '1.5 KB', '150 KB', '–']);
  });

  it('times', () => {
    const now = Date.parse('2026-08-01T12:00:00Z');
    expect(formatRelative('2026-08-01T11:57:00Z', now)).toBe('3 min ago');
    expect(formatRelative('2026-08-01T14:00:00Z', now)).toBe('in 2 h');
    expect(formatRelative('2026-08-01T11:59:50Z', now)).toBe('just now');
    expect(formatRelative(null, now)).toBe('–');
  });

  it('counts', () => {
    expect(formatCount(1, 'policy', 'policies')).toBe('1 policy');
    expect(formatCount(2, 'policy', 'policies')).toBe('2 policies');
  });

  it.each([
    ['0 0 3 * * ?', 'Every day at 03:00'],
    ['0 30 2 * * ?', 'Every day at 02:30'],
    ['0 0 3 ? * MON', 'Every Monday at 03:00'],
    ['0 0 3 ? * 2', 'Every Monday at 03:00'],
    ['0 0 * * * ?', 'Every hour'],
    ['0 */15 * * * ?', 'Every 15 minutes'],
    ['0 3/10 * * * ?', 'Every 10 minutes'],
    ['', 'Only when started by hand'],
    // Better the expression than a guess.
    ['0 0 3 1 * ?', '0 0 3 1 * ?'],
    ['0 0 3 ? * MON-FRI', '0 0 3 ? * MON-FRI'],
    ['0 */7 * * * ?', '0 */7 * * * ?'],
    ['every day', 'every day'],
  ])('the schedule %s', (cron, expected) => {
    expect(describeSchedule(cron)).toBe(expected);
  });
});

describe('disks', () => {
  const store = (name: string, capacity: number | null, available: number | null) =>
    ({ name, type: 'File', capacityInBytes: capacity, availableSpaceInBytes: available }) as BlobStore;

  /** The bar compared the size of the store with the free space, and showed 0 % for a full disk. */
  it('are as full as the disk is, whoever fills it', () => {
    const [disk] = disksOf([store('default', 1000 * GB, 70 * GB)]);
    expect(disk.usedPercent).toBe(93);
    expect(levelOf(disk)).toBe('warning');
  });

  it('are listed once, however many stores are on them', () => {
    const disks = disksOf([
      store('a', 1000 * GB, 70 * GB),
      store('b', 1000 * GB, 70 * GB - 4096),
      store('c', 500 * GB, 400 * GB),
      store('s3', null, null),
    ]);
    expect(disks.map((disk) => disk.stores)).toEqual([['a', 'b'], ['c']]);
  });

  it('are critical when hardly anything is left', () => {
    expect(levelOf({ usedPercent: 98, available: 200 * GB })).toBe('critical');
    expect(levelOf({ usedPercent: 50, available: GB / 2 })).toBe('critical');
    expect(levelOf({ usedPercent: 89, available: 50 * GB })).toBe('ok');
  });
});

it('a task counts as failed until it runs again', () => {
  expect(hasFailed(task({ lastRunResult: 'ERROR' }))).toBe(true);
  expect(hasFailed(task({ lastRunResult: 'ERROR', currentState: 'RUNNING' }))).toBe(false);
  expect(hasFailed(task({ lastRunResult: 'STOPPED' }))).toBe(false);
});

it('the check for missing content goes through all pages', async () => {
  const lost = { assetId: 'a', path: 'x.jar', missingParts: [] };
  mockFetch([
    {
      match: '/admin/missing-blobs',
      responses: [
        { body: { items: [], checked: 500, continuationToken: 'next' } },
        { body: { items: [lost], checked: 20, continuationToken: null } },
      ],
    },
  ]);
  const progress = vi.fn();
  const result = await checkMissingContent(progress);
  expect(result).toMatchObject({ checked: 520, missing: [lost] });
  expect(progress).toHaveBeenCalledTimes(2);
});

describe('a page whose file is gone after an upgrade', () => {
  const reload = vi.fn();
  afterEach(() => {
    vi.unstubAllGlobals();
    sessionStorage.clear();
    reload.mockClear();
  });

  type Lazy = { _init: (payload: unknown) => unknown; _payload: unknown };
  /** What React does with the component when it renders it. */
  async function load(page: unknown): Promise<unknown> {
    const { _init, _payload } = page as Lazy;
    try {
      return _init(_payload);
    } catch (pending) {
      if (pending instanceof Promise) return Promise.race([pending, new Promise((done) => setTimeout(() => done('waiting'), 20))]);
      throw pending;
    }
  }

  it('reloads the application, but only once', async () => {
    vi.stubGlobal('location', { ...window.location, reload });
    const gone = () => Promise.reject(new Error('Failed to fetch dynamically imported module'));

    expect(await load(lazyPage(gone))).toBe('waiting');
    expect(reload).toHaveBeenCalledTimes(1);

    await expect(load(lazyPage(gone))).rejects.toThrow('Failed to fetch');
    expect(reload).toHaveBeenCalledTimes(1);
  });
});
