export const MAX_BCRYPT_BYTES = 72;
export const MIN_PASSWORD_CODE_POINTS = 8;
export const MAX_PDF_SIZE_BYTES = 20 * 1024 * 1024;
export const MIN_QUESTION_LENGTH = 3;
export const MAX_QUESTION_LENGTH = 1000;
export const MIN_FULL_NAME_LENGTH = 2;
export const MAX_FULL_NAME_LENGTH = 100;
export const MAX_CONVERSATION_TITLE_LENGTH = 200;

const EMAIL_PATTERN = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
const UNICODE_LETTER_PATTERN = /\p{L}/u;
const UNICODE_DIGIT_PATTERN = /\p{Nd}/u;
const PDF_SIGNATURE = [0x25, 0x50, 0x44, 0x46, 0x2d]; // %PDF-

const utf8Encoder = new TextEncoder();

export interface PasswordValidationResult {
  readonly valid: boolean;
  readonly byteLength: number;
  readonly codePointLength: number;
  readonly hasLetter: boolean;
  readonly hasDigit: boolean;
  readonly errors: readonly string[];
}

/** Returns the UTF-8 byte length after Unicode NFC normalization (matches backend BCrypt limit). */
export function utf8ByteLength(value: string): number {
  return utf8Encoder.encode(value.normalize('NFC')).length;
}

/**
 * Mirrors backend @BcryptSafePassword validation rules for immediate UX feedback.
 * Never trims the password value. The backend remains authoritative.
 */
export function validatePassword(rawPassword: string): PasswordValidationResult {
  const normalized = rawPassword.normalize('NFC');
  const codePointLength = Array.from(normalized).length;
  const byteLength = utf8Encoder.encode(normalized).length;
  const hasLetter = UNICODE_LETTER_PATTERN.test(normalized);
  const hasDigit = UNICODE_DIGIT_PATTERN.test(normalized);
  const errors: string[] = [];

  if (codePointLength < MIN_PASSWORD_CODE_POINTS) {
    errors.push(`Password must be at least ${MIN_PASSWORD_CODE_POINTS} characters long.`);
  }
  if (!hasLetter) {
    errors.push('Password must contain at least one letter.');
  }
  if (!hasDigit) {
    errors.push('Password must contain at least one digit.');
  }
  if (byteLength > MAX_BCRYPT_BYTES) {
    errors.push(
      `Password must be at most ${MAX_BCRYPT_BYTES} bytes in UTF-8 (fewer characters if it contains accented letters or emoji).`,
    );
  }

  return {
    valid: errors.length === 0,
    byteLength,
    codePointLength,
    hasLetter,
    hasDigit,
    errors,
  };
}

/** Compares two passwords after Unicode NFC normalization without trimming. */
export function passwordsMatchAfterNfc(first: string, second: string): boolean {
  return first.normalize('NFC') === second.normalize('NFC');
}

export function validateFullName(rawName: string): string | null {
  const trimmed = rawName.trim();
  if (trimmed.length === 0) {
    return 'Full name is required.';
  }
  if (trimmed.length < MIN_FULL_NAME_LENGTH || trimmed.length > MAX_FULL_NAME_LENGTH) {
    return `Full name must be between ${MIN_FULL_NAME_LENGTH} and ${MAX_FULL_NAME_LENGTH} characters.`;
  }
  return null;
}

export function validateEmail(rawEmail: string): string | null {
  const trimmed = rawEmail.trim();
  if (trimmed.length === 0) {
    return 'Email address is required.';
  }
  if (trimmed.length > 255 || !EMAIL_PATTERN.test(trimmed)) {
    return 'Enter a valid email address.';
  }
  return null;
}

export function validateQuestion(rawQuestion: string): string | null {
  const trimmed = rawQuestion.trim();
  if (trimmed.length === 0) {
    return 'Please enter a question.';
  }
  if (trimmed.length < MIN_QUESTION_LENGTH || trimmed.length > MAX_QUESTION_LENGTH) {
    return `Question must be between ${MIN_QUESTION_LENGTH} and ${MAX_QUESTION_LENGTH} characters.`;
  }
  return null;
}

export function validateConversationTitle(rawTitle: string): string | null {
  if (rawTitle.length > MAX_CONVERSATION_TITLE_LENGTH) {
    return `Title must not exceed ${MAX_CONVERSATION_TITLE_LENGTH} characters.`;
  }
  return null;
}

/** Performs fast client-side PDF metadata checks before uploading. */
export function validatePdfFileMeta(file: Pick<File, 'name' | 'size' | 'type'>): string | null {
  if (file.size === 0) {
    return 'The selected file is empty.';
  }
  if (file.size > MAX_PDF_SIZE_BYTES) {
    return 'The file exceeds the maximum allowed size of 20 MB.';
  }
  const hasPdfExtension = file.name.toLowerCase().endsWith('.pdf');
  const hasPdfMime = file.type === 'application/pdf';
  if (!hasPdfExtension && !hasPdfMime) {
    return 'Only PDF files (.pdf) are supported.';
  }
  return null;
}

function readBlobPrefix(blob: Blob): Promise<ArrayBuffer> {
  if (typeof blob.arrayBuffer === 'function') {
    return blob.arrayBuffer();
  }
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => {
      if (reader.result instanceof ArrayBuffer) {
        resolve(reader.result);
      } else {
        reject(new Error('Could not read file bytes.'));
      }
    };
    reader.onerror = () => reject(reader.error ?? new Error('Could not read file bytes.'));
    reader.readAsArrayBuffer(blob);
  });
}

/** Checks for the `%PDF-` signature within the first 1,024 bytes of a file. */
export async function hasPdfMagicBytes(file: Blob): Promise<boolean> {
  if (file.size < PDF_SIGNATURE.length) {
    return false;
  }
  const buffer = await readBlobPrefix(file.slice(0, 1024));
  const bytes = new Uint8Array(buffer);
  for (let i = 0; i <= bytes.length - PDF_SIGNATURE.length; i++) {
    let matched = true;
    for (let j = 0; j < PDF_SIGNATURE.length; j++) {
      if (bytes[i + j] !== PDF_SIGNATURE[j]) {
        matched = false;
        break;
      }
    }
    if (matched) {
      return true;
    }
  }
  return false;
}

/** Prevents open redirects when returning users to a saved post-login path. */
export function isSafeInternalPath(path: unknown): path is string {
  return (
    typeof path === 'string' &&
    path.startsWith('/') &&
    !path.startsWith('//') &&
    !path.includes('\\')
  );
}
