import { Navigate, useLocation } from 'react-router-dom';
import { useAuth } from './AuthContext';
import PasswordChangeGate from './PasswordChangeGate';
import type { ReactNode } from 'react';

interface Props {
  children: ReactNode;
}

export default function ProtectedRoute({ children }: Props) {
  const { isAuthenticated } = useAuth();
  const location = useLocation();

  if (!isAuthenticated) {
    return <Navigate to="/login" state={{ from: location.pathname + location.search }} replace />;
  }

  return <PasswordChangeGate>{children}</PasswordChangeGate>;
}
