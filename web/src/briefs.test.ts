import { describe, expect, it } from 'vitest';
import { formatHighlight, headlineStats } from './briefs';

describe('headlineStats', () => {
  it('returns available counters in consistent order and ignores missing ones', () => {
    expect(headlineStats({ investigated: 30, baseline: 12, proposals: 4, assessments: 38, failed: 2 })).toEqual([
      { label: 'Investigated', value: 30 },
      { label: 'Checked by rules', value: 12 },
      { label: 'Proposals', value: 4 },
      { label: 'Assessments', value: 38 },
      { label: 'Left for next run', value: 2 },
    ]);
    expect(headlineStats({ investigated: 5, proposals: 1 })).toEqual([
      { label: 'Investigated', value: 5 },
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
