import { BrowserRouter, Routes, Route } from 'react-router-dom';
import { AuthProvider, ADMIN_ROLE } from './auth/AuthContext';
import { ToastProvider } from './components/Toast';
import ErrorBoundary from './components/ErrorBoundary';
import ProtectedRoute from './auth/ProtectedRoute';
import RequireRole from './auth/RequireRole';
import AppLayout from './layout/AppLayout';
import LoginPage from './auth/LoginPage';
import NotFoundPage from './layout/NotFoundPage';
import { lazyPage } from './lib/lazyPage';

// Each page is a file of its own, so opening one does not mean downloading all of them.
const DashboardPage = lazyPage(() => import('./pages/DashboardPage'));
const RepositoryListPage = lazyPage(() => import('./pages/repositories/RepositoryListPage'));
const RepositoryCreatePage = lazyPage(() => import('./pages/repositories/RepositoryCreatePage'));
const RepositoryDetailPage = lazyPage(() => import('./pages/repositories/RepositoryDetailPage'));
const RepositoryEditPage = lazyPage(() => import('./pages/repositories/RepositoryEditPage'));
const BrowsePage = lazyPage(() => import('./pages/browse/BrowsePage'));
const BrowseRepositoryPage = lazyPage(() => import('./pages/browse/BrowseRepositoryPage'));
const ComponentDetailPage = lazyPage(() => import('./pages/browse/ComponentDetailPage'));
const SearchPage = lazyPage(() => import('./pages/search/SearchPage'));
const UploadPage = lazyPage(() => import('./pages/upload/UploadPage'));
const BlobStoresPage = lazyPage(() => import('./pages/blobstores/BlobStoresPage'));
const UsersPage = lazyPage(() => import('./pages/security/UsersPage'));
const RolesPage = lazyPage(() => import('./pages/security/RolesPage'));
const RepositoryPermissionsPage = lazyPage(
  () => import('./pages/security/permissions/RepositoryPermissionsPage'),
);
const LdapPage = lazyPage(() => import('./pages/security/LdapPage'));
const SslCertificatesPage = lazyPage(() => import('./pages/security/SslCertificatesPage'));
const AnonymousAccessPage = lazyPage(() => import('./pages/security/AnonymousAccessPage'));
const NvdFirewallPage = lazyPage(() => import('./pages/security/NvdFirewallPage'));
const RepositoryFirewallPage = lazyPage(() => import('./pages/security/RepositoryFirewallPage'));
const QuarantineQueuePage = lazyPage(() => import('./pages/security/firewall/QuarantineQueuePage'));
const PolicyListPage = lazyPage(() => import('./pages/security/firewall/PolicyListPage'));
const PolicyEditorPage = lazyPage(() => import('./pages/security/firewall/PolicyEditorPage'));
const ExemptionsPage = lazyPage(() => import('./pages/security/firewall/ExemptionsPage'));
const StatusPage = lazyPage(() => import('./pages/system/StatusPage'));
const TasksPage = lazyPage(() => import('./pages/system/TasksPage'));
const AuditLogPage = lazyPage(() => import('./pages/system/AuditLogPage'));
const AccountPage = lazyPage(() => import('./pages/account/AccountPage'));
const CleanupPoliciesPage = lazyPage(() => import('./pages/cache/CleanupPoliciesPage'));
const RoutingRulesPage = lazyPage(() => import('./pages/routing/RoutingRulesPage'));
const LicensePage = lazyPage(() => import('./pages/system/LicensePage'));
const HttpProxyPage = lazyPage(() => import('./pages/system/HttpProxyPage'));
const MissingContentPage = lazyPage(() => import('./pages/system/MissingContentPage'));

export default function App() {
  return (
    <ErrorBoundary>
    <BrowserRouter>
      <AuthProvider>
        <ToastProvider>
          <Routes>
            <Route path="/login" element={<LoginPage />} />

            <Route
              element={
                <ProtectedRoute>
                  <AppLayout />
                </ProtectedRoute>
              }
            >
              <Route path="/" element={<DashboardPage />} />
              <Route path="/browse" element={<BrowsePage />} />
              <Route path="/browse/:repositoryName" element={<BrowseRepositoryPage />} />
              <Route path="/browse/:repositoryName/components/:componentId" element={<ComponentDetailPage />} />
              <Route path="/search" element={<SearchPage />} />
              <Route path="/upload" element={<UploadPage />} />

              {/*
                Administration - Repository, open to any logged-in account.

                Reading, creating and updating a repository are deliberately
                not administrator-only on the server: the documented
                provisioning recipes do all three with an account that is none.
                What an account may do with a repository comes with it from the
                server, so controls are hidden inside the pages, not by taking
                the pages away.
              */}
              <Route path="/admin/repositories" element={<RepositoryListPage />} />
              <Route path="/admin/repositories/create" element={<RepositoryCreatePage />} />
              <Route path="/admin/repositories/:name" element={<RepositoryDetailPage />} />
              <Route path="/admin/repositories/:name/edit" element={<RepositoryEditPage />} />

              {/* Administration - System, open to any logged-in account */}
              <Route path="/admin/status" element={<StatusPage />} />

              {/*
                Administrator-only screens. Grouping them under one guard keeps
                a pasted URL behaving like a click in the navigation, and keeps
                a non-administrator out of pages that would render as nothing
                but permission errors. The list of routes below is the one in
                auth/adminAreas.ts, which the sidebar filters by — the two have
                to stay in step.
              */}
              <Route element={<RequireRole role={ADMIN_ROLE} />}>
                {/* Security */}
                <Route path="/admin/users" element={<UsersPage />} />
                <Route path="/admin/roles" element={<RolesPage />} />
                <Route path="/admin/repository-permissions" element={<RepositoryPermissionsPage />} />
                <Route path="/admin/ldap" element={<LdapPage />} />
                <Route path="/admin/ssl" element={<SslCertificatesPage />} />
                <Route path="/admin/anonymous" element={<AnonymousAccessPage />} />
                <Route path="/admin/nvd-firewall" element={<NvdFirewallPage />} />
                <Route path="/admin/firewall" element={<RepositoryFirewallPage />} />
                <Route path="/admin/firewall/quarantine" element={<QuarantineQueuePage />} />
                <Route path="/admin/firewall/policies" element={<PolicyListPage />} />
                <Route path="/admin/firewall/policies/:id" element={<PolicyEditorPage />} />
                <Route path="/admin/firewall/exemptions" element={<ExemptionsPage />} />

                {/* System */}
                <Route path="/admin/http-proxy" element={<HttpProxyPage />} />
                <Route path="/admin/license" element={<LicensePage />} />

                {/*
                  Operational administration. Each of these pages has one
                  subject and one endpoint prefix, and the server closed the
                  prefix whole — reads included. There is nothing on them a
                  non-administrator could still do, so the guard takes the
                  route rather than dimming half the screen.
                */}
                <Route path="/admin/tasks" element={<TasksPage />} />
                <Route path="/admin/blobstores" element={<BlobStoresPage />} />
                <Route path="/admin/cleanup" element={<CleanupPoliciesPage />} />
                <Route path="/admin/routing-rules" element={<RoutingRulesPage />} />
                <Route path="/admin/audit" element={<AuditLogPage />} />
                <Route path="/admin/missing-content" element={<MissingContentPage />} />
              </Route>

              {/* Account */}
              <Route path="/account" element={<AccountPage />} />

              {/* Saying so beats landing on the dashboard, which looks as if the click had gone wrong. */}
              <Route path="*" element={<NotFoundPage />} />
            </Route>

          </Routes>
        </ToastProvider>
      </AuthProvider>
    </BrowserRouter>
    </ErrorBoundary>
  );
}
