/* ── API response types matching backend DTOs ────────────────────────── */

export interface Repository {
  name: string;
  format: string;
  type: string;
  url: string;
  online: boolean;
  /** Missing from the answer of an older server. */
  blobStoreName?: string;
  attributes: Record<string, unknown>;
  componentCount: number;
  assetCount: number;
  totalSize: number;
  /** Why the server currently skips the upstream of a proxy repository, null if it does not. */
  upstreamOutage?: string | null;
  /** What the caller may do with it, for hiding the rest. */
  permissions?: RepositoryPermissions;
}

export interface RepositoryPermissions {
  upload: boolean;
  deleteArtifacts: boolean;
  changeSettings: boolean;
  deleteRepository: boolean;
}

export interface CreateRepositoryRequest {
  name: string;
  format: string;
  type: string;
  online: boolean;
  blobStoreName: string;
  attributes: Record<string, unknown>;
}

export interface Component {
  id: string;
  repository: string;
  format: string;
  group: string;
  name: string;
  version: string;
  assets: Asset[];
}

export interface Asset {
  id: string;
  downloadUrl: string;
  path: string;
  repository: string;
  format: string;
  checksumMd5: string | null;
  checksumSha1: string | null;
  checksumSha256: string | null;
  checksumSha512: string | null;
  contentType: string;
  lastModified: string;
  lastDownloaded: string | null;
  fileSize: number;
}

export interface PageResponse<T> {
  items: T[];
  continuationToken: string | null;
  /** How many there are on all pages together. Only some lists say. */
  total?: number | null;
}

export type UserStatus = 'ACTIVE' | 'CHANGE_PASSWORD' | 'LOCKED' | 'DISABLED';

export interface ApiUser {
  userId: string;
  firstName: string;
  lastName: string;
  emailAddress: string;
  source: string;
  status: UserStatus;
  readOnly: boolean;
  roles: string[];
  /** Those of the roles that come from LDAP groups, and go with them. */
  externalRoles?: string[];
}

export interface RepositoryPermissionSettings {
  enforced: boolean;
  updatedAt: string;
  /** null if nobody has changed it since the installation */
  updatedBy: string | null;
}

/** Something an account did lately that its roles do not allow. */
export interface RepositoryPermissionLoss {
  userId: string;
  /** Anonymous access rather than an account. */
  guest: boolean;
  repository: string;
  format: string;
  permission: 'read' | 'add' | 'edit' | 'delete';
  requests: number;
  lastAt: string;
  /** false for uploads that may still be possible: the roles have one of add and edit */
  certain: boolean;
}

export interface RepositoryPermissionPreview {
  since: string;
  /** The oldest entry of the audit log if it does not reach back to `since`, else null. */
  coveredSince: string | null;
  losses: RepositoryPermissionLoss[];
}

export interface RoleXO {
  id: string;
  name: string;
  description: string;
  source: string;
  readOnly: boolean;
  privileges: string[];
  roles: string[];
}

export interface BlobStore {
  name: string;
  type: string;
  blobCount: number;
  totalSizeInBytes: number;
  availableSpaceInBytes: number | null;
  /** Size of the disk the store is on. Other stores and programs use it as well. */
  capacityInBytes?: number | null;
  repositories?: string[];
  config: Record<string, unknown>;
}

export interface TaskXO {
  id: string;
  name: string;
  type: string;
  cronExpression: string;
  config: Record<string, unknown>;
  enabled: boolean;
  currentState: 'WAITING' | 'RUNNING' | 'STOPPING';
  lastRun: string | null;
  lastRunResult: string | null;
  nextRun: string | null;
  message: string | null;
}

/** Whether the upstream of a proxy repository answers. */
export interface Upstream {
  repository: string;
  format: string;
  remoteUrl: string | null;
  online: boolean;
  /** UNKNOWN: nobody has asked it since the server was started. */
  state: 'OK' | 'FAILING' | 'UNKNOWN';
  lastSuccess: string | null;
  lastFailure: string | null;
  /** Goes on where "The upstream" ends, as in "does not answer within the time limit". */
  problem: string | null;
}

/** How the files of a blob store and the artifacts in the database match. */
export interface BlobStoreCheck {
  blobStore: string;
  /** null if the task "Check blob stores" has not run yet, and then there is no report. */
  checkedAt: string | null;
  report: {
    blobs: number;
    bytes: number;
    /** Files no artifact uses and nobody is going to delete. */
    orphanedBlobs: number;
    orphanedBytes: number;
    orphanedExamples: string[];
    /** Whether the check has noted them for deletion. */
    orphanedBlobsRemoved: boolean;
    /** Why it has not, although it is allowed to. */
    removalPreventedBy: string | null;
    assetsWithoutContent: number;
    foreignFiles: number;
    foreignBytes: number;
  } | null;
  /** Files of deleted and replaced artifacts that will be deleted after the grace period. */
  waiting: { blobs: number; bytes: number };
}

/** An artifact in the database whose file is gone from the blob store. */
export interface MissingBlob {
  assetId: string;
  repository: string;
  format: string;
  path: string;
  blobRef: string;
  size: number | null;
  lastModified: string | null;
  /** For Docker images: the layers that are gone. */
  missingParts: string[];
}

export interface MissingBlobsResponse {
  items: MissingBlob[];
  checked: number;
  continuationToken: string | null;
}

/** Components that lost their last file in an earlier version. */
export interface EmptyComponents {
  count: number;
  /** The first of them. */
  examples: { repository: string; format: string; namespace: string | null; name: string; version: string; createdAt: string }[];
}

export interface AuditLogXO {
  id: number;
  timestamp: string;
  userId: string;
  action: string;
  repository: string;
  path: string;
  sourceUrl: string | null;
  size: number | null;
  ipAddress: string;
  format: string;
  durationMs: number | null;
}

export interface TokenResponse {
  token: string;
}

export interface StatusCheck {
  status: string;
  version: string;
  edition: string;
}

export interface SystemMetrics {
  blobStores: BlobStoreMetric[];
  repositories: RepositoryMetric[];
  totals: TotalMetrics;
}

export interface BlobStoreMetric {
  name: string;
  type: string;
  blobCount: number;
  totalSizeBytes: number;
  availableSpaceBytes: number | null;
}

export interface RepositoryMetric {
  name: string;
  format: string;
  type: string;
  componentCount: number;
  assetCount: number;
}

export interface TotalMetrics {
  repositories: number;
  components: number;
  assets: number;
  totalBlobSizeBytes: number;
}

export interface AnonymousAccessSettings {
  enabled: boolean;
  userId: string;
  realmName: string;
}

export interface SslCertificateXO {
  id: string;
  pem: string;
  subjectCn: string;
  issuerCn: string;
  issuerOrg: string | null;
  fingerprint: string;
  issuedOn: string;
  expiresOn: string;
  createdAt: string;
  /** Whether connections rely on it. Not the case for certificates from before 0.12.0 until somebody confirms them. */
  trusted: boolean;
  expired: boolean;
}

/** Networks MegaRepo may fetch from, and reverse proxies it believes (System → HTTP). */
export interface NetworkSettings {
  allowedPrivateNetworks: string[];
  approvedHttpProxies: string[];
  trustedProxies: string[];
  /** Set for the deployment, read-only here. */
  configuredPrivateNetworks: string[];
  configuredTrustedProxies: string[];
  /** Addresses that sent X-Forwarded-* headers and were not believed. */
  ignoredProxies: string[];
}

export interface LdapServerXO {
  name: string;
  sortOrder: number;
  protocol: string;
  hostname: string;
  port: number;
  searchBase: string;
  authScheme: string;
  authUsername: string | null;
  authPassword: string | null;
  connectionTimeout: number;
  retryDelay: number;
  maxRetries: number;
  userBaseDn: string | null;
  userSubtree: boolean;
  userObjectClass: string;
  userIdAttribute: string;
  userNameAttribute: string;
  userEmailAttribute: string;
  ldapGroupsAsRoles: boolean;
  groupType: string;
  groupBaseDn: string | null;
  groupSubtree: boolean;
  groupObjectClass: string | null;
  groupIdAttribute: string | null;
  groupMemberAttribute: string | null;
  groupMemberFormat: string | null;
  userMemberOfAttribute: string | null;
  enabled: boolean;
}

export interface CleanupPolicyXO {
  name: string;
  format: string;
  notes: string;
  criteria: CleanupCriteria;
  /** Where the policy applies. Without any it deletes nothing. */
  repositories?: string[];
  /** Criteria this version does not know. The policy deletes nothing while it has any. */
  unknownCriteria?: string[];
}

export interface CleanupCriteria {
  lastBlobUpdated?: number;
  lastDownloaded?: number;
  regex?: string;
  releaseType?: 'RELEASES' | 'PRERELEASES';
  retainNVersions?: number;
}

export interface CreateCleanupPolicyRequest {
  name: string;
  format: string | null;
  notes: string | null;
  criteria: CleanupCriteria;
  repositories: string[];
}

export interface CleanupPreviewResponse {
  /** The first of them. */
  assetsToDelete: Asset[];
  /** Of all. */
  totalSize: number;
  count: number;
}

export interface RoutingRuleXO {
  name: string;
  description: string;
  mode: string;
  matchers: string[];
  createdAt: string;
  /** Proxy repositories that use the rule. Without any, it has no effect. */
  repositories: string[];
}

export interface LicenseStatus {
  licensed: boolean;
  company: string | null;
  email: string | null;
  issuedAt: string | null;
  activeUsers: number;
  requiresPurchase: boolean;
  message: string;
}

export interface NvdFirewallSettings {
  enabled: boolean;
  /** Write-only: never returned. Empty keeps the stored key. */
  apiKey: string | null;
  apiKeySet: boolean;
  removeApiKey: boolean;
  cvssThreshold: number;
}

/**
 * Runtime configuration of the global outbound (egress) HTTP proxy
 * (System → HTTP). The `password` is write-only: it is never returned by the API
 * (`passwordSet` tells whether one is stored); send a blank password on update to
 * keep the stored one. `source` is read-only metadata: "database" when the
 * UI-managed values are active, "environment" when the deployment-side
 * (Helm/env) fallback applies.
 */
export interface OutboundProxySettings {
  enabled: boolean;
  host: string | null;
  port: number;
  username: string | null;
  password: string | null;
  passwordSet: boolean;
  nonProxyHosts: string | null;
  configured: boolean;
  source: 'database' | 'environment';
}

export interface NvdSyncState {
  status: 'IDLE' | 'SYNCING' | 'ERROR';
  mode: 'FULL' | 'DELTA' | null;
  startedAt: string | null;
  lastSyncAt: string | null;
  lastSuccessAt: string | null;
  totalCves: number;
  syncedCves: number;
  totalResults: number | null;
  errorMessage: string | null;
}

export interface NvdBlock {
  id: number;
  timestamp: string;
  userId: string | null;
  repository: string;
  path: string;
  componentKey: string;
  maxCvssScore: number;
  cveDetails: Array<{
    cveId: string;
    cvssScore: number;
    severity: string | null;
    description: string | null;
  }>;
}

export interface NvdWhitelistEntry {
  id: number;
  entryType: 'COMPONENT' | 'CVE';
  value: string;
  reason: string | null;
  addedAt: string;
  addedBy: string | null;
}

// ── Repository Firewall (Administration → Security → Repository Firewall) ──

/** Configured intent for a repository. Says nothing about what actually happens. */
export type FirewallMode = 'OFF' | 'AUDIT' | 'QUARANTINE';

/**
 * What the firewall actually does for a repository, once the global enforcement
 * switch and the configured mode are taken together. Resolved by the backend so
 * the UI cannot drift from it.
 *
 * `QUARANTINE_NOT_ENFORCED` is the state that matters: the repository is
 * configured for blocking and blocks nothing, because the instance is not armed.
 * Never render it as "Quarantine".
 */
export type FirewallEffectiveState =
  | 'NOT_EVALUATED'
  | 'OBSERVING'
  | 'QUARANTINE_NOT_ENFORCED'
  | 'BLOCKING';

export interface FirewallEnforcement {
  enabled: boolean;
  updatedAt: string;
  updatedBy: string | null;
  /** Exact phrase that must be sent to turn enforcement on. Never needed to turn it off. */
  requiredConfirmation: string;
}

export interface FirewallRepositoryState {
  repositoryId: string;
  repositoryName: string;
  format: string;
  type: string;
  mode: FirewallMode;
  failMode: 'FAIL_OPEN' | 'FAIL_CLOSED' | null;
  effectiveState: FirewallEffectiveState;
  /** False when no per-repository row exists and the instance default applies. */
  configured: boolean;
  violations: number;
  updatedAt: string | null;
  /**
   * Assigned policy (Phase 2, B2). Optional because a server that predates the
   * policy assignment endpoint sends neither — which is not the same as "no
   * policy assigned". `undefined` ⇒ unknown, `null` ⇒ the instance default.
   */
  policyId?: string | null;
  policyName?: string | null;
}

export interface FirewallStateSummary {
  blocking: number;
  quarantineNotEnforced: number;
  observing: number;
  notEvaluated: number;
}

/** One consistent snapshot — switch, repositories and summary from a single read. */
export interface FirewallOverview {
  enforcement: FirewallEnforcement;
  violationWindowDays: number;
  summary: FirewallStateSummary;
  repositories: FirewallRepositoryState[];
  /**
   * `megarepo.firewall.facts.enabled`. Optional: older servers do not report it.
   * Only an explicit `false` may be rendered as "facts are off" — see
   * `FactsDisabledBanner`, which stays silent on `undefined` rather than
   * claiming a state it has not been told.
   */
  factsEnabled?: boolean;
}

export interface FirewallViolation {
  id: number;
  repositoryId: string | null;
  repositoryName: string;
  purl: string;
  policyId: string | null;
  ruleType: string;
  action: 'WARN' | 'BLOCK';
  advisoryIds: string[];
  occurredAt: string;
  requestContext: Record<string, unknown>;
}

/** Supported repository formats */
export type RepositoryFormat = 'maven2' | 'pypi' | 'npm' | 'nuget' | 'raw' | 'docker';

/** Supported repository types */
export type WritePolicy = 'ALLOW' | 'ALLOW_ONCE' | 'DENY';
export type RepositoryType = 'hosted' | 'proxy' | 'group';
