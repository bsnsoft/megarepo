import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, screen } from '@testing-library/react';
import TasksPage from './TasksPage';
import { addHandler, mockFetch, renderPage, type MockFetch } from '../../test/harness';

function task(currentState: string, lastRunResult: string | null = null, message: string | null = null) {
  return {
    id: 't1', name: 'Cleanup', type: 'repository.cleanup', cronExpression: '0 0 1 * * ?', config: {}, enabled: true,
    currentState, lastRun: null, lastRunResult, nextRun: null, message,
  };
}

function reads(mock: MockFetch) {
  return mock.calls.filter((call) => call.method === 'GET').length;
}

async function pass(milliseconds: number) {
  await act(() => vi.advanceTimersByTimeAsync(milliseconds));
}

async function open(currentState: string): Promise<MockFetch> {
  const mock = mockFetch([
    { match: '/tasks', body: [task(currentState)] },
    { match: '/tasks/t1/run', method: 'POST', status: 204 },
  ]);
  renderPage(<TasksPage />);
  await pass(0);
  return mock;
}

describe('running tasks', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  it('follows a task until it has ended', async () => {
    const mock = await open('WAITING');

    addHandler(mock, { match: '/tasks', method: 'GET', body: [task('RUNNING')] });
    fireEvent.click(screen.getByRole('button', { name: 'Run Cleanup' }));
    await pass(0);
    expect(screen.getByText('Running')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Run Cleanup' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Stop Cleanup' })).toBeInTheDocument();

    addHandler(mock, { match: '/tasks', method: 'GET', body: [task('WAITING', 'ERROR', 'disk full')] });
    await pass(3000);
    expect(screen.getByText('Failed')).toBeInTheDocument();
    expect(screen.getAllByText(/disk full/)).not.toHaveLength(0);
    expect(screen.getByRole('button', { name: 'Run Cleanup' })).toBeEnabled();

    const before = reads(mock);
    await pass(60_000);
    expect(reads(mock)).toBe(before);
  });

  it('cannot start a task that is still stopping', async () => {
    await open('STOPPING');

    expect(screen.getByRole('button', { name: 'Run Cleanup' })).toBeDisabled();
    expect(screen.queryByRole('button', { name: 'Stop Cleanup' })).not.toBeInTheDocument();
  });

  it('says so when another instance was faster', async () => {
    const mock = await open('WAITING');
    addHandler(mock, { match: '/tasks/t1/run', method: 'POST', status: 409, body: { status: 409, message: 'running' } });

    fireEvent.click(screen.getByRole('button', { name: 'Run Cleanup' }));
    await pass(0);

    expect(screen.getByText('This task is already running')).toBeInTheDocument();
  });
});
