import { describe, expect, it } from 'vitest';
import { formatHighlight, headlineStats } from './briefs';

describe('headlineStats', () => {
  it('returns available counters in consistent order and ignores missing ones', () => {
    expect(headlineStats({ fetched: 42, investigated: 30, proposals: 4, assessments: 26, overflow: 12 })).toEqual([
      { label: 'Fetched', value: 42 },
      { label: 'Investigated', value: 30 },
      { label: 'Proposals', value: 4 },
      { label: 'Assessments', value: 26 },
      { label: 'Overflow', value: 12 },
    ]);
    expect(headlineStats({ fetched: 5, proposals: 1 })).toEqual([
      { label: 'Fetched', value: 5 },
      { label: 'Proposals', value: 1 },
    ]);
    expect(headlineStats(undefined)).toEqual([]);
  });
});

describe('formatHighlight', () => {
  it('formats title, metadata, and rationale with neutral fallback', () => {
    expect(
      formatHighlight({
        detectionId: 'd-1',
        mmsi: '273000001',
        type: 'UNEXPLAINED_GAP',
        outcome: 'PROPOSE_CASE',
        category: 'DELIBERATE_SHUTDOWN',
        title: 'Unexplained gap south of Kotka',
        rationale: 'Gap in well-covered waters.',
      }),
    ).toEqual({
      title: 'Unexplained gap south of Kotka',
      meta: 'MMSI 273000001 · Unexplained AIS gap · propose case · deliberate shutdown',
      rationale: 'Gap in well-covered waters.',
    });

    expect(formatHighlight({ mmsi: '230000001', type: 'LOITERING' })).toEqual({
      title: 'Loitering',
      meta: 'MMSI 230000001 · Loitering',
      rationale: null,
    });
  });
});
