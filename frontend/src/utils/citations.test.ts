import { describe, expect, it } from 'vitest';
import type { CitationSource } from '../types';
import {
  buildCitationSourceMap,
  parseCitationSegments,
  parseInlineCitations,
} from './citations';

function makeSource(index: number, overrides: Partial<CitationSource> = {}): CitationSource {
  return {
    index,
    documentId: `doc-${index}`,
    documentName: `document-${index}.pdf`,
    pageStart: index,
    pageEnd: index,
    similarity: 0.85,
    snippet: `Excerpt from source ${index}.`,
    ...overrides,
  };
}

describe('citations utility', () => {
  it('parses a valid single citation marker', () => {
    const source = makeSource(1);
    const segments = parseInlineCitations('Employees receive 24 days [1].', [source]);

    expect(segments).toEqual([
      { type: 'text', value: 'Employees receive 24 days ' },
      { type: 'citation', index: 1, source, raw: '[1]' },
      { type: 'text', value: '.' },
    ]);
  });

  it('handles repeated citations of the same source', () => {
    const source = makeSource(1);
    const segments = parseInlineCitations('Rule A [1] and Rule B [1].', [source]);

    const citations = segments.filter((seg) => seg.type === 'citation');
    expect(citations).toHaveLength(2);
    expect(citations[0]).toEqual({ type: 'citation', index: 1, source, raw: '[1]' });
    expect(citations[1]).toEqual({ type: 'citation', index: 1, source, raw: '[1]' });
  });

  it('handles multiple citations in one sentence (comma group, adjacent, and separated)', () => {
    const s1 = makeSource(1);
    const s2 = makeSource(2);
    const s3 = makeSource(3);
    const segments = parseInlineCitations('See [1, 3], then [1][2], and finally [3].', [
      s1,
      s2,
      s3,
    ]);

    expect(segments).toEqual([
      { type: 'text', value: 'See ' },
      { type: 'citation', index: 1, source: s1, raw: '[1]' },
      { type: 'text', value: ' ' },
      { type: 'citation', index: 3, source: s3, raw: '[3]' },
      { type: 'text', value: ', then ' },
      { type: 'citation', index: 1, source: s1, raw: '[1]' },
      { type: 'citation', index: 2, source: s2, raw: '[2]' },
      { type: 'text', value: ', and finally ' },
      { type: 'citation', index: 3, source: s3, raw: '[3]' },
      { type: 'text', value: '.' },
    ]);
  });

  it('preserves non-contiguous backend citation indexes without renumbering', () => {
    const s2 = makeSource(2, { documentName: 'handbook.pdf', pageStart: 6, pageEnd: 6 });
    const s5 = makeSource(5, { documentName: 'policy.pdf', pageStart: 10, pageEnd: 11 });
    const segments = parseInlineCitations('Point [1] is unverified, [2] and [5] are valid.', [
      s2,
      s5,
    ]);

    expect(segments).toEqual([
      { type: 'text', value: 'Point [1] is unverified, ' },
      { type: 'citation', index: 2, source: s2, raw: '[2]' },
      { type: 'text', value: ' and ' },
      { type: 'citation', index: 5, source: s5, raw: '[5]' },
      { type: 'text', value: ' are valid.' },
    ]);
  });

  it('leaves unknown citation indexes and fully unknown groups as inert text', () => {
    const s1 = makeSource(1);
    const segments = parseInlineCitations('Known [1], unknown [9], group [8, 9], mixed [1, 9].', [
      s1,
    ]);

    expect(segments).toEqual([
      { type: 'text', value: 'Known ' },
      { type: 'citation', index: 1, source: s1, raw: '[1]' },
      { type: 'text', value: ', unknown [9], group [8, 9], mixed ' },
      { type: 'citation', index: 1, source: s1, raw: '[1]' },
      { type: 'text', value: ' [9].' },
    ]);
  });

  it('leaves malformed markers, prose brackets, and Markdown link syntax inert', () => {
    const s1 = makeSource(1);
    const input =
      '[] [ ] [0] [01] [-1] [+1] [1a] [1,] [,1] [1.5] [Note] [Section 2] [1](https://evil.example) valid [1]';
    const segments = parseInlineCitations(input, [s1]);

    expect(segments).toEqual([
      {
        type: 'text',
        value:
          '[] [ ] [0] [01] [-1] [+1] [1a] [1,] [,1] [1.5] [Note] [Section 2] [1](https://evil.example) valid ',
      },
      { type: 'citation', index: 1, source: s1, raw: '[1]' },
    ]);
  });

  it('skips citations inside inline code spans without blocking later citations', () => {
    const s1 = makeSource(1);
    const input = 'Use `[1]` or ``code `[1]` here`` and stray ` tick then cite [1].';
    const segments = parseInlineCitations(input, [s1]);

    expect(segments).toEqual([
      {
        type: 'text',
        value: 'Use `[1]` or ``code `[1]` here`` and stray ` tick then cite ',
      },
      { type: 'citation', index: 1, source: s1, raw: '[1]' },
      { type: 'text', value: '.' },
    ]);
  });

  it('skips citations inside backtick and tilde fenced code blocks', () => {
    const s1 = makeSource(1);
    const input = [
      'Before [1]',
      '```txt',
      'literal [1]',
      '```',
      '~~~md',
      'tilde [1]',
      '~~~',
      'After [1]',
    ].join('\n');

    const segments = parseInlineCitations(input, [s1]);
    expect(segments).toEqual([
      { type: 'text', value: 'Before ' },
      { type: 'citation', index: 1, source: s1, raw: '[1]' },
      {
        type: 'text',
        value: '\n```txt\nliteral [1]\n```\n~~~md\ntilde [1]\n~~~\nAfter ',
      },
      { type: 'citation', index: 1, source: s1, raw: '[1]' },
    ]);
  });

  it('returns plain text when sources array is empty, null, or undefined', () => {
    const text = 'Answer [1] and [2].';
    expect(parseInlineCitations(text, [])).toEqual([{ type: 'text', value: text }]);
    expect(parseInlineCitations(text, null)).toEqual([{ type: 'text', value: text }]);
    expect(parseInlineCitations(text, undefined)).toEqual([{ type: 'text', value: text }]);
    expect(parseCitationSegments('', buildCitationSourceMap([makeSource(1)]))).toEqual([]);
  });

  it('ignores non-positive or non-integer source indices in buildCitationSourceMap', () => {
    const valid = makeSource(3);
    const map = buildCitationSourceMap([
      makeSource(0),
      makeSource(-2),
      { ...makeSource(1), index: 1.5 },
      valid,
      makeSource(3, { documentName: 'duplicate.pdf' }),
    ]);

    expect(map.size).toBe(1);
    expect(map.get(3)).toBe(valid);
  });
});
