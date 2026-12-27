import Button from './Button';
import Notice from './Notice';

interface ErrorStateProps {
  title?: string;
  message?: string;
  onRetry?: () => void;
}

/** In place of the data. An empty list would say that there is none. */
export default function ErrorState({
  title = 'Failed to load data',
  message = 'Something went wrong while loading. Please try again.',
  onRetry,
}: ErrorStateProps) {
  return (
    <div className="p-4">
      <Notice tone="danger" title={title} action={onRetry && <Button onClick={onRetry}>Retry</Button>}>
        {message}
      </Notice>
    </div>
  );
}
