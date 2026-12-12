import { detectionLabel, type BriefHighlight, type BriefStats } from './analystApi';

export interface StatBadge {
  label: string;
  value: number;
}

/** Extracts headline numeric counters from a daily brief's stats object in a fixed display order. */
export function headlineStats(stats: BriefStats | null | undefined): StatBadge[] {
  if (!stats) return [];
  const entries: [string, number | undefined][] = [
    ['Investigated', stats.investigated],
    ['Checked by rules', stats.baseline],
    ['Proposals', stats.proposals],
    ['Assessments', stats.assessments],
    ['Left for next run', stats.failed],
  ];
  return entries
    .filter(([, value]) => typeof value === 'number' && Number.isFinite(value))
    .map(([label, value]) => ({ label, value: value as number }));
}

/** Formats a highlight entry into a neutral title + subtitle for the Briefs tab. */
export function formatHighlight(item: BriefHighlight): { title: string; meta: string; rationale: string | null } {
  const title = item.title?.trim() || (item.type ? detectionLabel(item.type) : 'Detection highlight');
  const parts: string[] = [];
  if (item.mmsi) parts.push(`MMSI ${item.mmsi}`);
  if (item.type) parts.push(detectionLabel(item.type));
  if (item.outcome) parts.push(item.outcome.replace(/_/g, ' ').toLowerCase());
  if (item.category) parts.push(item.category.replace(/_/g, ' ').toLowerCase());
  return {
    title,
    meta: parts.join(' · '),
    rationale: item.rationale?.trim() || null,
  };
}
