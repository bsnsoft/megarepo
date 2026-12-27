import { useLocation } from 'react-router-dom';
import { LinkButton } from '../components/Button';
import Page from '../components/Page';

export default function NotFoundPage() {
  const { pathname } = useLocation();
  return (
    <Page title="Page not found" narrow>
      <p className="mb-4 text-sm text-gray-700">
        There is no page at <code className="break-all font-mono">{pathname}</code>.
      </p>
      <LinkButton to="/" variant="primary">
        Go to the dashboard
      </LinkButton>
    </Page>
  );
}
