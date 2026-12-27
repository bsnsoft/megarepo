import { Component, type ErrorInfo, type ReactNode } from 'react';
import Button from './Button';
import Notice from './Notice';

interface Props {
  children: ReactNode;
  fallback?: ReactNode;
}

interface State {
  hasError: boolean;
  error: Error | null;
}

export default class ErrorBoundary extends Component<Props, State> {
  constructor(props: Props) {
    super(props);
    this.state = { hasError: false, error: null };
  }

  static getDerivedStateFromError(error: Error): State {
    return { hasError: true, error };
  }

  componentDidCatch(error: Error, info: ErrorInfo): void {
    console.error('ErrorBoundary caught an error:', error, info.componentStack);
  }

  handleRetry = (): void => {
    this.setState({ hasError: false, error: null });
  };

  render(): ReactNode {
    if (this.state.hasError) {
      if (this.props.fallback) {
        return this.props.fallback;
      }
      return (
        <div className="mx-auto max-w-2xl p-6">
          <Notice
            tone="danger"
            title="This page could not be shown"
            action={<Button onClick={this.handleRetry}>Try again</Button>}
          >
            An unexpected error occurred: {this.state.error?.message || 'no details available'}
          </Notice>
        </div>
      );
    }
    return this.props.children;
  }
}
