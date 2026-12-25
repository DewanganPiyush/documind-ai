const BYTE_UNITS = ['B', 'KB', 'MB', 'GB'] as const;

/** Formats a byte count into a concise human-readable size (e.g. "1.7 MB"). */
export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes < 0) {
    return '0 B';
  }
  if (bytes < 1024) {
    return `${Math.round(bytes)} B`;
  }
  let value = bytes / 1024;
  let unitIndex = 1;
  while (value >= 1024 && unitIndex < BYTE_UNITS.length - 1) {
    value /= 1024;
    unitIndex++;
  }
  return `${value >= 10 ? value.toFixed(0) : value.toFixed(1)} ${BYTE_UNITS[unitIndex]}`;
}

/** Formats an ISO timestamp using the browser's locale. Returns a fallback string for invalid dates. */
export function formatDateTime(isoTimestamp: string | null | undefined): string {
  if (!isoTimestamp) {
    return '—';
  }
  const date = new Date(isoTimestamp);
  if (Number.isNaN(date.getTime())) {
    return '—';
  }
  return new Intl.DateTimeFormat(undefined, {
    year: 'numeric',
    month: 'short',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
  }).format(date);
}

/** Formats an ISO timestamp as a compact relative string (e.g. "5m ago", "2d ago"). */
export function formatRelativeTime(
  isoTimestamp: string | null | undefined,
  nowMs: number = Date.now(),
): string {
  if (!isoTimestamp) {
    return '—';
  }
  const date = new Date(isoTimestamp);
  if (Number.isNaN(date.getTime())) {
    return '—';
  }
  const diffSeconds = Math.round((nowMs - date.getTime()) / 1000);
  if (diffSeconds < 45) {
    return 'just now';
  }
  const diffMinutes = Math.round(diffSeconds / 60);
  if (diffMinutes < 60) {
    return `${diffMinutes}m ago`;
  }
  const diffHours = Math.round(diffMinutes / 60);
  if (diffHours < 24) {
    return `${diffHours}h ago`;
  }
  const diffDays = Math.round(diffHours / 24);
  if (diffDays < 30) {
    return `${diffDays}d ago`;
  }
  return formatDateTime(isoTimestamp);
}

/** Formats a 1-based PDF page span ("Page 6" or "Pages 10–11"). */
export function formatPageRange(pageStart: number, pageEnd: number): string {
  if (pageStart === pageEnd) {
    return `Page ${pageStart}`;
  }
  return `Pages ${pageStart}–${pageEnd}`;
}

/** Formats a cosine similarity score (0..1) as a rounded percentage string. */
export function formatSimilarityPercent(similarity: number): string {
  if (!Number.isFinite(similarity)) {
    return '0%';
  }
  const clamped = Math.min(1, Math.max(0, similarity));
  return `${Math.round(clamped * 100)}%`;
}

/** Truncates text cleanly on a character boundary with an ellipsis. */
export function truncateText(text: string, maxLength: number): string {
  if (maxLength <= 0) {
    return '';
  }
  if (text.length <= maxLength) {
    return text;
  }
  return `${text.slice(0, Math.max(0, maxLength - 1)).trimEnd()}…`;
}
