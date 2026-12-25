import type { CitationSource } from '../types';

export type CitationSegment =
  | { readonly type: 'text'; readonly value: string }
  | {
      readonly type: 'citation';
      readonly index: number;
      readonly source: CitationSource;
      readonly raw: string;
    };

const NUMERIC_CITATION_GROUP_PATTERN = /^\[\s*[1-9]\d*(?:\s*,\s*[1-9]\d*)*\s*\]$/;
const FENCE_OPEN_PATTERN = /^[ ]{0,3}(`{3,}|~{3,})/;

function appendText(segments: CitationSegment[], value: string): void {
  if (value.length === 0) {
    return;
  }
  const previous = segments[segments.length - 1];
  if (previous && previous.type === 'text') {
    segments[segments.length - 1] = { type: 'text', value: previous.value + value };
  } else {
    segments.push({ type: 'text', value });
  }
}

function parsePositiveIndex(rawDigits: string): number | null {
  const value = Number(rawDigits);
  if (!Number.isSafeInteger(value) || value < 1) {
    return null;
  }
  return value;
}

/**
 * Checks whether a fenced code block (``` or ~~~) starts at `start`.
 * If so, returns the index immediately after the closing fence line (or `text.length` if unclosed).
 */
function findFencedCodeBlockEnd(text: string, start: number): number | null {
  if (start > 0 && text[start - 1] !== '\n') {
    return null;
  }
  const openMatch = FENCE_OPEN_PATTERN.exec(text.slice(start));
  if (!openMatch) {
    return null;
  }

  const fence = openMatch[1];
  const fenceChar = fence[0];
  const minFenceLength = fence.length;

  let lineEnd = text.indexOf('\n', start);
  if (lineEnd === -1) {
    return text.length;
  }

  let cursor = lineEnd + 1;
  while (cursor < text.length) {
    const nextNewline = text.indexOf('\n', cursor);
    const currentLineEnd = nextNewline === -1 ? text.length : nextNewline;
    const line = text.slice(cursor, currentLineEnd).replace(/\r$/, '');

    // Closing fence: 0–3 leading spaces, same char repeated >= opening length, optional trailing spaces/tabs.
    let idx = 0;
    while (idx < line.length && idx < 3 && line[idx] === ' ') {
      idx++;
    }
    let fenceLen = 0;
    while (idx + fenceLen < line.length && line[idx + fenceLen] === fenceChar) {
      fenceLen++;
    }
    if (fenceLen >= minFenceLength) {
      const rest = line.slice(idx + fenceLen);
      if (/^[ \t]*$/.test(rest)) {
        return nextNewline === -1 ? text.length : nextNewline + 1;
      }
    }

    if (nextNewline === -1) {
      return text.length;
    }
    cursor = nextNewline + 1;
    lineEnd = nextNewline;
  }

  return lineEnd >= start ? text.length : null;
}

/**
 * Checks whether an inline backtick code span starts at `start`.
 * Returns the index immediately after the matching closing backtick run, or `null` if unmatched.
 */
function findInlineCodeSpanEnd(text: string, start: number): number | null {
  if (text[start] !== '`') {
    return null;
  }
  let openLen = 0;
  while (start + openLen < text.length && text[start + openLen] === '`') {
    openLen++;
  }

  let cursor = start + openLen;
  while (cursor < text.length) {
    if (text[cursor] === '\n') {
      // Stop inline span scanning at blank line (paragraph boundary).
      let check = cursor + 1;
      while (check < text.length && (text[check] === ' ' || text[check] === '\t' || text[check] === '\r')) {
        check++;
      }
      if (check < text.length && text[check] === '\n') {
        return null;
      }
    }

    if (text[cursor] === '`') {
      let closeLen = 0;
      while (cursor + closeLen < text.length && text[cursor + closeLen] === '`') {
        closeLen++;
      }
      if (closeLen === openLen) {
        return cursor + closeLen;
      }
      cursor += closeLen;
      continue;
    }

    cursor++;
  }

  return null;
}

/**
 * Builds a lookup map keyed by the original 1-based backend `CitationSource.index`.
 * Never renumbers non-contiguous indices; invalid indices are ignored.
 */
export function buildCitationSourceMap(
  sources?: readonly CitationSource[] | null,
): ReadonlyMap<number, CitationSource> {
  const map = new Map<number, CitationSource>();
  if (!sources || sources.length === 0) {
    return map;
  }
  for (const source of sources) {
    if (Number.isSafeInteger(source.index) && source.index >= 1 && !map.has(source.index)) {
      map.set(source.index, source);
    }
  }
  return map;
}

/**
 * Splits plain text into inert text segments and server-backed citation segments.
 *
 * Guarantees:
 * - Preserves original backend citation indices (e.g. `[2]`, `[5]`).
 * - Leaves unknown indices, malformed brackets, prose brackets, and Markdown link syntax inert.
 * - Skips fenced code blocks and inline code spans so code examples never become citation chips.
 */
export function parseCitationSegments(
  text: string,
  sourceMap: ReadonlyMap<number, CitationSource>,
): readonly CitationSegment[] {
  if (text.length === 0) {
    return [];
  }
  if (sourceMap.size === 0) {
    return [{ type: 'text', value: text }];
  }

  const segments: CitationSegment[] = [];
  let cursor = 0;

  while (cursor < text.length) {
    // 1. Skip fenced code blocks verbatim.
    const fenceEnd = findFencedCodeBlockEnd(text, cursor);
    if (fenceEnd !== null) {
      appendText(segments, text.slice(cursor, fenceEnd));
      cursor = fenceEnd;
      continue;
    }

    const ch = text[cursor];

    // 2. Skip inline backtick code spans verbatim; unmatched backticks stay literal text.
    if (ch === '`') {
      const codeEnd = findInlineCodeSpanEnd(text, cursor);
      if (codeEnd !== null) {
        appendText(segments, text.slice(cursor, codeEnd));
        cursor = codeEnd;
      } else {
        let runEnd = cursor;
        while (runEnd < text.length && text[runEnd] === '`') {
          runEnd++;
        }
        appendText(segments, text.slice(cursor, runEnd));
        cursor = runEnd;
      }
      continue;
    }

    // 3. Inspect non-nested bracket groups `[...]` outside code contexts.
    if (ch === '[') {
      const closeBracket = text.indexOf(']', cursor + 1);
      if (closeBracket === -1) {
        appendText(segments, text.slice(cursor));
        break;
      }
      const nestedOpen = text.indexOf('[', cursor + 1);
      if (nestedOpen !== -1 && nestedOpen < closeBracket) {
        // Skip ahead so outer `[` becomes plain text and inner `[` is evaluated cleanly.
        appendText(segments, text.slice(cursor, nestedOpen));
        cursor = nestedOpen;
        continue;
      }

      const token = text.slice(cursor, closeBracket + 1);
      const afterClose = closeBracket + 1;

      // Never treat Markdown link syntax like `[1](https://example.com)` as a citation chip.
      if (text[afterClose] === '(' || !NUMERIC_CITATION_GROUP_PATTERN.test(token)) {
        appendText(segments, token);
        cursor = afterClose;
        continue;
      }

      const parts = token.slice(1, -1).split(',');
      if (parts.length === 1) {
        const index = parsePositiveIndex(parts[0].trim());
        const source = index !== null ? sourceMap.get(index) : undefined;
        if (index !== null && source !== undefined) {
          segments.push({ type: 'citation', index, source, raw: token });
        } else {
          appendText(segments, token);
        }
        cursor = afterClose;
        continue;
      }

      // Multi-citation group such as `[1, 3]` or mixed `[1, 9]`.
      const parsedIndices = parts.map((part) => parsePositiveIndex(part.trim()));
      const hasAnyValid = parsedIndices.some((idx) => idx !== null && sourceMap.has(idx));
      if (!hasAnyValid) {
        appendText(segments, token);
        cursor = afterClose;
        continue;
      }

      parsedIndices.forEach((index, itemPos) => {
        if (itemPos > 0) {
          appendText(segments, ' ');
        }
        const source = index !== null ? sourceMap.get(index) : undefined;
        if (index !== null && source !== undefined) {
          segments.push({ type: 'citation', index, source, raw: `[${index}]` });
        } else {
          appendText(segments, `[${parts[itemPos].trim()}]`);
        }
      });
      cursor = afterClose;
      continue;
    }

    appendText(segments, ch);
    cursor++;
  }

  return segments;
}

/** Convenience wrapper that builds the source map and splits `text` in a single call. */
export function parseInlineCitations(
  text: string,
  sources?: readonly CitationSource[] | null,
): readonly CitationSegment[] {
  return parseCitationSegments(text, buildCitationSourceMap(sources));
}
