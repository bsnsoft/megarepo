import { api } from '../api/client';

export interface HealthComponent {
  status: string;
  details?: Record<string, unknown>;
}

export interface Health {
  status: string;
  components?: Record<string, HealthComponent>;
}

/**
 * The health check of the server, the same that monitoring and Kubernetes ask. Unlike
 * `/status/check`, which only proves that the server answers, it looks at the database and the disk.
 *
 * @returns `null` if a proxy in front of MegaRepo keeps `/actuator` to itself
 */
export async function fetchHealth(): Promise<Health | null> {
  const token = api.getToken();
  const response = await fetch('/actuator/health', {
    headers: { 'X-Requested-With': 'XMLHttpRequest', ...(token ? { Authorization: `Bearer ${token}` } : {}) },
  });
  try {
    // A server with a problem answers 503, and says in the body what it is.
    const body = (await response.json()) as Health;
    return typeof body?.status === 'string' ? body : null;
  } catch {
    return null;
  }
}
