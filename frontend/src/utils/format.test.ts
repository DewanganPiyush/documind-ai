import { describe, expect, it } from 'vitest';
import {
  formatBytes,
  formatDateTime,
  formatPageRange,
  formatRelativeTime,
  formatSimilarityPercent,
  truncateText,
} from './format';

describe('format utilities', () => {
  it('formats byte sizes cleanly', () => {
    expect(formatBytes(0)).toBe('0 B');
    expect(formatBytes(512)).toBe('512 B');
    expect(formatBytes(2048)).toBe('2.0 KB');
    expect(formatBytes(15 * 1024 * 1024)).toBe('15 MB');
  });

  it('formats page spans, similarity percentages, dates, and truncated text', () => {
    expect(formatPageRange(6, 6)).toBe('Page 6');
    expect(formatPageRange(10, 11)).toBe('Pages 10–11');
    expect(formatSimilarityPercent(0.846)).toBe('85%');
    expect(formatSimilarityPercent(1.5)).toBe('100%');
    expect(formatDateTime(null)).toBe('—');
    expect(formatDateTime('not-a-date')).toBe('—');

    const now = Date.parse('2026-12-25T18:00:00Z');
    expect(formatRelativeTime('2026-12-25T17:59:45Z', now)).toBe('just now');
    expect(formatRelativeTime('2026-12-25T17:55:00Z', now)).toBe('5m ago');
    expect(formatRelativeTime('2026-12-25T15:00:00Z', now)).toBe('3h ago');
    expect(formatRelativeTime('2026-12-23T18:00:00Z', now)).toBe('2d ago');
    expect(truncateText('Hello world', 5)).toBe('Hell…');
    expect(truncateText('Hi', 5)).toBe('Hi');
  });
});
