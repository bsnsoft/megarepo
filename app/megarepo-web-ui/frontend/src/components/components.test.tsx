import { useState } from 'react';
import { describe, expect, it, vi } from 'vitest';
import { act, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { repository } from '../test/fixtures';
import { renderPage } from '../test/harness';
import ConfirmDialog from './ConfirmDialog';
import { CodeBlock } from './CopyButton';
import DataTable from './DataTable';
import Dialog from './Dialog';
import { Field, TextInput } from './Field';
import MemberPicker from './MemberPicker';
import Tabs from './Tabs';

describe('Dialog', () => {
  function Example({ onClose }: { onClose: () => void }) {
    const [open, setOpen] = useState(false);
    return (
      <>
        <button onClick={() => setOpen(true)}>Open</button>
        {open && (
          <Dialog
            title="Example"
            onClose={() => {
              onClose();
              setOpen(false);
            }}
            footer={<button>Last</button>}
          >
            <input aria-label="First field" />
          </Dialog>
        )}
      </>
    );
  }

  it('takes the focus, keeps it, and gives it back', async () => {
    const user = userEvent.setup();
    render(<Example onClose={() => {}} />);
    await user.click(screen.getByRole('button', { name: 'Open' }));

    const dialog = screen.getByRole('dialog', { name: 'Example' });
    expect(dialog).toHaveAttribute('aria-modal', 'true');
    expect(screen.getByLabelText('First field')).toHaveFocus();
    await user.tab();
    expect(screen.getByRole('button', { name: 'Last' })).toHaveFocus();
    await user.tab();
    expect(within(dialog).getByRole('button', { name: 'Close' })).toHaveFocus();
    await user.tab({ shift: true });
    expect(screen.getByRole('button', { name: 'Last' })).toHaveFocus();

    await user.keyboard('{Escape}');
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Open' })).toHaveFocus();
  });

  /** It used to close, and what had been typed was gone. */
  it('stays open when somebody clicks next to it', async () => {
    const user = userEvent.setup();
    const onClose = vi.fn();
    render(<Example onClose={onClose} />);
    await user.click(screen.getByRole('button', { name: 'Open' }));
    await user.click(screen.getByRole('dialog').parentElement as HTMLElement);
    expect(onClose).not.toHaveBeenCalled();
  });
});

describe('ConfirmDialog', () => {
  it('has the harmless answer ready for Enter', async () => {
    const user = userEvent.setup();
    const onConfirm = vi.fn();
    const onCancel = vi.fn();
    render(<ConfirmDialog open title="Delete it?" message="Gone" confirmLabel="Delete file" onConfirm={onConfirm} onCancel={onCancel} />);
    await user.keyboard('{Enter}');
    expect(onCancel).toHaveBeenCalledTimes(1);
    expect(onConfirm).not.toHaveBeenCalled();
  });

  it('does nothing until the phrase is typed, and says so', async () => {
    const user = userEvent.setup();
    const onConfirm = vi.fn();
    render(
      <ConfirmDialog open title="Delete it?" message="Gone" phrase="releases" confirmLabel="Delete repository" onConfirm={onConfirm} onCancel={() => {}} />,
    );
    await user.type(screen.getByRole('textbox'), 'release');
    await user.click(screen.getByRole('button', { name: 'Delete repository' }));
    expect(onConfirm).not.toHaveBeenCalled();
    expect(screen.getByRole('alert')).toHaveTextContent('Type releases exactly');
    await user.type(screen.getByRole('textbox'), 's{Enter}');
    expect(onConfirm).toHaveBeenCalledTimes(1);
  });

  it('cannot be confirmed twice', async () => {
    const user = userEvent.setup();
    let finish = () => {};
    const onConfirm = vi.fn(() => new Promise<void>((resolve) => (finish = resolve)));
    render(<ConfirmDialog open title="Run?" message="" confirmLabel="Run it" onConfirm={onConfirm} onCancel={() => {}} />);
    await user.click(screen.getByRole('button', { name: 'Run it' }));
    expect(screen.getByRole('button', { name: 'Run it' })).toBeDisabled();
    await user.click(screen.getByRole('button', { name: 'Run it' }));
    expect(onConfirm).toHaveBeenCalledTimes(1);
    await act(async () => finish());
    expect(screen.getByRole('button', { name: 'Run it' })).toBeEnabled();
  });
});

describe('DataTable', () => {
  const rows = Array.from({ length: 60 }, (_, index) => ({ name: `row-${String(index).padStart(2, '0')}`, size: 60 - index }));
  const table = (
    <MemoryRouter>
      <DataTable
        data={rows}
        keyField="name"
        pageSize={25}
        rowHref={(row) => `/rows/${row.name}`}
        searchPlaceholder="Filter rows"
        columns={[
          { key: 'name', label: 'Name', sortable: true },
          { key: 'size', label: 'Size', sortable: true, sortType: 'number', align: 'right' },
        ]}
      />
    </MemoryRouter>
  );

  /** On page 3, a filter with few matches showed an empty page. */
  it('shows the matches of a filter from any page', async () => {
    const user = userEvent.setup();
    render(table);
    await user.click(screen.getByRole('button', { name: 'Next' }));
    await user.click(screen.getByRole('button', { name: 'Next' }));
    expect(screen.getByText('51–60 of 60')).toBeInTheDocument();
    await user.type(screen.getByRole('searchbox', { name: 'Filter rows' }), 'row-07');
    expect(screen.getByRole('link', { name: 'row-07' })).toHaveAttribute('href', '/rows/row-07');
    expect(screen.getByText('1 match')).toBeInTheDocument();
  });

  it('is sorted with the keyboard, and tells how', async () => {
    const user = userEvent.setup();
    render(table);
    screen.getByRole('button', { name: 'Size' }).focus();
    await user.keyboard('{Enter}');
    expect(screen.getByRole('columnheader', { name: 'Size' })).toHaveAttribute('aria-sort', 'ascending');
    expect(screen.getAllByRole('link')[0]).toHaveTextContent('row-59');
    await user.keyboard('{Enter}');
    expect(screen.getByRole('columnheader', { name: 'Size' })).toHaveAttribute('aria-sort', 'descending');
    expect(screen.getAllByRole('link')[0]).toHaveTextContent('row-00');
  });

  it('tells "nothing matches" from "nothing there"', async () => {
    const user = userEvent.setup();
    render(table);
    await user.type(screen.getByRole('searchbox'), 'unknown');
    expect(screen.getByText('Nothing matches the filter.')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Clear filter' }));
    expect(screen.getAllByRole('link')).toHaveLength(25);
  });
});

describe('MemberPicker', () => {
  const candidates = [repository('central', 'maven2', 'proxy'), repository('releases', 'maven2', 'hosted'), repository('snapshots', 'maven2', 'hosted')];

  function Example({ initial }: { initial: string[] }) {
    const [members, setMembers] = useState(initial);
    return <MemberPicker members={members} onChange={setMembers} repositories={candidates} />;
  }
  const names = () => screen.queryAllByRole('listitem').map((item) => /[a-z]+/.exec(item.textContent ?? '')?.[0]);

  it('adds all of them with the own repositories first', async () => {
    render(<Example initial={[]} />);
    await userEvent.click(screen.getByRole('button', { name: 'Add all 3' }));
    expect(names()).toEqual(['releases', 'snapshots', 'central']);
  });

  it('changes the order, which decides who delivers a file', async () => {
    const user = userEvent.setup();
    render(<Example initial={['central', 'releases', 'snapshots']} />);
    expect(screen.getByRole('button', { name: 'Move central up' })).toBeDisabled();
    await user.click(screen.getByRole('button', { name: 'Move snapshots up' }));
    await user.click(screen.getByRole('button', { name: 'Move snapshots up' }));
    expect(names()).toEqual(['snapshots', 'central', 'releases']);
    await user.click(screen.getByRole('button', { name: 'Remove central' }));
    expect(names()).toEqual(['snapshots', 'releases']);
  });

  it('keeps a member it does not know', () => {
    render(<Example initial={['nested-group']} />);
    expect(names()).toEqual(['nested']);
  });
});

it('Field connects a control with its hint and its error', () => {
  render(
    <Field label="Name" hint="Part of the address" error="Enter a name.">
      {(field) => <TextInput {...field} />}
    </Field>,
  );
  const input = screen.getByLabelText('Name');
  expect(input).toBeInvalid();
  expect(input).toHaveAccessibleDescription('Enter a name. Part of the address');
});

it('Tabs are changed with the arrow keys', async () => {
  const user = userEvent.setup();
  function Example() {
    const [active, setActive] = useState('a');
    return (
      <Tabs
        label="Tool"
        active={active}
        onChange={setActive}
        tabs={[
          { id: 'a', label: 'Maven', content: 'pom.xml' },
          { id: 'b', label: 'Gradle', content: 'build.gradle' },
        ]}
      />
    );
  }
  render(<Example />);
  screen.getByRole('tab', { name: 'Maven' }).focus();
  await user.keyboard('{ArrowRight}');
  expect(screen.getByRole('tab', { name: 'Gradle' })).toHaveFocus();
  expect(screen.getByRole('tabpanel', { name: 'Gradle' })).toHaveTextContent('build.gradle');
});

/** `navigator.clipboard` only exists on https and localhost. */
it('copies on plain http as well', async () => {
  const user = userEvent.setup();
  vi.stubGlobal('navigator', { ...navigator, clipboard: undefined });
  let copied = '';
  document.execCommand = vi.fn(() => {
    copied = (document.activeElement as HTMLTextAreaElement).value;
    return true;
  });
  renderPage(<CodeBlock title="Terminal" code="npm install ui" />);
  await user.click(screen.getByRole('button', { name: 'Copy Terminal' }));
  expect(copied).toBe('npm install ui');
  expect(await screen.findByRole('status')).toHaveTextContent('Copied');
  vi.unstubAllGlobals();
});
