import { describe, expect, it } from 'vitest';
import {
  MAX_PDF_SIZE_BYTES,
  hasPdfMagicBytes,
  isSafeInternalPath,
  passwordsMatchAfterNfc,
  utf8ByteLength,
  validateConversationTitle,
  validateEmail,
  validateFullName,
  validatePassword,
  validatePdfFileMeta,
  validateQuestion,
} from './validation';

describe('validation utilities', () => {
  it('enforces the exact 72-byte UTF-8 BCrypt limit across ASCII, euro, and emoji inputs', () => {
    const ascii72 = `a1${'x'.repeat(70)}`;
    expect(utf8ByteLength(ascii72)).toBe(72);
    expect(validatePassword(ascii72).valid).toBe(true);
    expect(validatePassword(`${ascii72}z`).valid).toBe(false);

    const euro72 = `a1b${'€'.repeat(23)}`;
    expect(utf8ByteLength(euro72)).toBe(72);
    expect(validatePassword(euro72).valid).toBe(true);
    expect(validatePassword(`${euro72}z`).valid).toBe(false);

    const emoji72 = `a1b2${'😀'.repeat(17)}`;
    expect(utf8ByteLength(emoji72)).toBe(72);
    expect(validatePassword(emoji72).valid).toBe(true);
    expect(validatePassword(`${emoji72}z`).valid).toBe(false);
  });

  it('enforces 8 code points, Unicode letter/digit rules, and NFC equality', () => {
    expect(validatePassword('ab12345').valid).toBe(false);
    expect(validatePassword('12345678').valid).toBe(false);
    expect(validatePassword('abcdefgh').valid).toBe(false);
    expect(validatePassword('€€€€€€€€').valid).toBe(false);
    expect(validatePassword('café1234').valid).toBe(true);

    const nfc = 'caf\u00e91234';
    const nfd = 'cafe\u03011234';
    expect(passwordsMatchAfterNfc(nfc, nfd)).toBe(true);
    expect(utf8ByteLength(nfc)).toBe(utf8ByteLength(nfd));
  });

  it('validates names, emails, questions, titles, and safe internal redirect paths', () => {
    expect(validateFullName('A')).not.toBeNull();
    expect(validateFullName('Jane Doe')).toBeNull();
    expect(validateEmail('not-an-email')).not.toBeNull();
    expect(validateEmail('jane@example.com')).toBeNull();
    expect(validateQuestion('  hi  ')).not.toBeNull();
    expect(validateQuestion('What is leave policy?')).toBeNull();
    expect(validateQuestion('x'.repeat(1001))).not.toBeNull();
    expect(validateConversationTitle('x'.repeat(201))).not.toBeNull();

    expect(isSafeInternalPath('/documents?status=FAILED')).toBe(true);
    expect(isSafeInternalPath('//evil.example')).toBe(false);
    expect(isSafeInternalPath('https://evil.example')).toBe(false);
    expect(isSafeInternalPath('/\\evil')).toBe(false);
  });

  it('validates PDF metadata and %PDF- magic bytes', async () => {
    expect(validatePdfFileMeta({ name: 'empty.pdf', size: 0, type: 'application/pdf' })).not.toBeNull();
    expect(
      validatePdfFileMeta({ name: 'huge.pdf', size: MAX_PDF_SIZE_BYTES + 1, type: 'application/pdf' }),
    ).not.toBeNull();
    expect(validatePdfFileMeta({ name: 'notes.txt', size: 100, type: 'text/plain' })).not.toBeNull();
    expect(validatePdfFileMeta({ name: 'guide.pdf', size: 100, type: 'application/pdf' })).toBeNull();

    const validBlob = new Blob(['%PDF-1.7\ncontent'], { type: 'application/pdf' });
    const fakeBlob = new Blob(['NOT A PDF FILE'], { type: 'application/pdf' });
    expect(await hasPdfMagicBytes(validBlob)).toBe(true);
    expect(await hasPdfMagicBytes(fakeBlob)).toBe(false);
  });
});
