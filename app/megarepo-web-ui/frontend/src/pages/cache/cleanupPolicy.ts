import type { CleanupCriteria, CleanupPolicyXO } from '../../types/api';

/** The criteria as the form holds them. Empty means that the criterion is not used. */
export interface CriteriaForm {
  lastBlobUpdated: string;
  lastDownloaded: string;
  retainNVersions: string;
  regex: string;
  releaseType: string;
}

export const NO_CRITERIA: CriteriaForm = {
  lastBlobUpdated: '',
  lastDownloaded: '',
  retainNVersions: '',
  regex: '',
  releaseType: '',
};

/** Starting points. They only fill the fields, which can then be changed. */
export const TEMPLATES: { label: string; criteria: Partial<CriteriaForm> }[] = [
  { label: 'Old files', criteria: { lastBlobUpdated: '30' } },
  { label: 'Unused files', criteria: { lastDownloaded: '90' } },
  { label: 'Keep last 5 versions', criteria: { retainNVersions: '5' } },
  { label: 'Old pre-releases', criteria: { releaseType: 'PRERELEASES', lastBlobUpdated: '7' } },
  { label: 'Keep last 5 pre-releases', criteria: { releaseType: 'PRERELEASES', retainNVersions: '5' } },
  { label: 'Old releases', criteria: { releaseType: 'RELEASES', lastBlobUpdated: '365' } },
];

export function criteriaToForm(criteria: CleanupCriteria): CriteriaForm {
  return {
    lastBlobUpdated: criteria.lastBlobUpdated?.toString() ?? '',
    lastDownloaded: criteria.lastDownloaded?.toString() ?? '',
    retainNVersions: criteria.retainNVersions?.toString() ?? '',
    regex: criteria.regex ?? '',
    releaseType: criteria.releaseType ?? '',
  };
}

export function formToCriteria(form: CriteriaForm): CleanupCriteria {
  const criteria: CleanupCriteria = {};
  if (form.lastBlobUpdated.trim()) criteria.lastBlobUpdated = Number(form.lastBlobUpdated);
  if (form.lastDownloaded.trim()) criteria.lastDownloaded = Number(form.lastDownloaded);
  if (form.retainNVersions.trim()) criteria.retainNVersions = Number(form.retainNVersions);
  if (form.regex.trim()) criteria.regex = form.regex.trim();
  if (form.releaseType) criteria.releaseType = form.releaseType as CleanupCriteria['releaseType'];
  return criteria;
}

export function validateCriteria(form: CriteriaForm): Partial<Record<keyof CriteriaForm, string>> {
  const errors: Partial<Record<keyof CriteriaForm, string>> = {};
  for (const key of ['lastBlobUpdated', 'lastDownloaded', 'retainNVersions'] as const) {
    if (form[key].trim() && !/^[1-9]\d{0,4}$/.test(form[key].trim())) {
      errors[key] = 'Enter a whole number, 1 or more, or leave the field empty.';
    }
  }
  return errors;
}

/** All criteria in one sentence, to read what one is about to delete. */
export function describeCriteria(criteria: CleanupCriteria): string | null {
  const conditions: string[] = [];
  const days = (count: number) => `${count} ${count === 1 ? 'day' : 'days'}`;
  if (criteria.lastBlobUpdated != null) {
    conditions.push(`have not been updated for ${days(criteria.lastBlobUpdated)}`);
  }
  if (criteria.lastDownloaded != null) {
    conditions.push(`have not been downloaded for ${days(criteria.lastDownloaded)}`);
  }
  if (criteria.retainNVersions != null) {
    conditions.push(
      criteria.retainNVersions === 1
        ? 'do not belong to the newest version of their component'
        : `do not belong to the newest ${criteria.retainNVersions} versions of their component`,
    );
  }
  if (criteria.regex) conditions.push(`have a path like ${criteria.regex}`);
  const subjects = { RELEASES: 'Files of releases', PRERELEASES: 'Files of pre-releases' };
  const subject = criteria.releaseType ? subjects[criteria.releaseType] : 'Files';
  if (conditions.length === 0) return criteria.releaseType ? `All ${subject.toLowerCase()}` : null;
  return `${subject} that ${conditions.join(' and ')}`;
}

export function appliesNowhere(policy: CleanupPolicyXO): boolean {
  return (policy.repositories ?? []).length === 0;
}
