import { useState } from 'react';
import { api } from '../../api/client';
import Button from '../../components/Button';
import ConfirmDialog from '../../components/ConfirmDialog';
import ErrorState from '../../components/ErrorState';
import { Card } from '../../components/Page';
import { useToast } from '../../components/Toast';
import { errorMessage, formatCount } from '../../lib/format';
import { useLoad } from '../../lib/useLoad';
import type { EmptyComponents } from '../../types/api';

/**
 * What versions before 0.12.0 left in the lists when the last file of a component was deleted. It
 * is only there if there are any: no new ones come up.
 */
export default function EmptyComponentsCard() {
  const { showToast } = useToast();
  const found = useLoad(() => api.get<EmptyComponents>('/admin/empty-components'), []);
  const [asking, setAsking] = useState(false);

  async function deleteAll(count: number) {
    try {
      await api.delete('/admin/empty-components');
      showToast('success', `${formatCount(count, 'component')} without files deleted`);
    } catch (error) {
      showToast('error', errorMessage(error, 'The components could not be deleted'));
    }
    setAsking(false);
    await found.reload();
  }

  if (found.error) {
    return (
      <ErrorState
        title="Failed to look for components without files"
        message={found.error}
        onRetry={() => void found.reload()}
      />
    );
  }
  if (!found.data || found.data.count === 0) return null;
  const { count, examples } = found.data;
  return (
    <Card
      title={`${formatCount(count, 'component')} without files`}
      description="Earlier versions left them in the lists and in the search when their last file was deleted. Nobody can download them."
    >
      <div className="space-y-3">
        <ul className="max-h-64 space-y-1 overflow-y-auto text-sm text-gray-800">
          {examples.map((item) => (
            <li key={`${item.repository}/${item.namespace}/${item.name}/${item.version}`} className="break-words">
              <span className="font-mono text-xs text-gray-950">
                {[item.namespace, item.name, item.version].filter(Boolean).join(':')}
              </span>{' '}
              in {item.repository}
            </li>
          ))}
          {count > examples.length && <li>and {(count - examples.length).toLocaleString()} more</li>}
        </ul>
        <Button variant="danger" onClick={() => setAsking(true)}>
          Delete {formatCount(count, 'component')}
        </Button>
      </div>
      <ConfirmDialog
        open={asking}
        title="Delete components without files"
        message={
          <p>
            {formatCount(count, 'entry', 'entries')} will disappear from the lists and the search of all repositories.
            Files are not affected: a component that has one is not deleted. This cannot be undone.
          </p>
        }
        confirmLabel={`Delete ${formatCount(count, 'component')}`}
        onConfirm={() => deleteAll(count)}
        onCancel={() => setAsking(false)}
      />
    </Card>
  );
}
