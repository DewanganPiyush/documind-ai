package com.documind.eval;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType0Font;

/**
 * Deterministic PDF generator for the Phase 3c RAG evaluation corpus using Apache PDFBox 3.0.8 and bundled
 * {@code LiberationSans-Regular.ttf}. Each {@code === PAGE N ===} fixture section maps to exactly one PDF page
 * so every evaluation fact's page number is guaranteed and reproducible.
 */
public final class EvalCorpusGenerator {

    public static final String HANDBOOK_RESOURCE = "eval/acme-employee-handbook.txt";
    public static final String SECURITY_RESOURCE = "eval/acme-it-security-policy.txt";
    public static final String TENANT_B_RESOURCE = "eval/tenant-b-confidential.txt";

    public static final String HANDBOOK_FILENAME = "acme-employee-handbook.pdf";
    public static final String SECURITY_FILENAME = "acme-it-security-policy.pdf";
    public static final String TENANT_B_FILENAME = "tenant-b-confidential.pdf";

    private static final String LIBERATION_SANS = "/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf";
    private static final Pattern PAGE_HEADER = Pattern.compile("^===\\s*PAGE\\s+(\\d+)\\s*===$");
    private static final int MAX_LINE_CHARS = 82;
    private static final float FONT_SIZE = 11f;
    private static final float LEADING = 14.5f;
    private static final float START_X = 48f;
    private static final float START_Y = 740f;
    private static final float MIN_Y = 50f;

    private EvalCorpusGenerator() {
    }

    public static byte[] generateHandbookPdf() {
        return generatePdf(HANDBOOK_RESOURCE);
    }

    public static byte[] generateSecurityPolicyPdf() {
        return generatePdf(SECURITY_RESOURCE);
    }

    public static byte[] generateTenantBSecretPdf() {
        return generatePdf(TENANT_B_RESOURCE);
    }

    public static byte[] generatePdf(String classpathResource) {
        Map<Integer, String> pages = parsePages(classpathResource);
        try (PDDocument doc = new PDDocument();
                InputStream fontStream = EvalCorpusGenerator.class.getResourceAsStream(LIBERATION_SANS);
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (fontStream == null) {
                throw new IllegalStateException("Missing bundled PDFBox font: " + LIBERATION_SANS);
            }
            PDType0Font font = PDType0Font.load(doc, fontStream);

            for (Map.Entry<Integer, String> entry : pages.entrySet()) {
                int pageNumber = entry.getKey();
                List<String> lines = wrapParagraphs(entry.getValue());
                float maxLines = (START_Y - MIN_Y) / LEADING;
                if (lines.size() > maxLines) {
                    throw new IllegalStateException(
                            "Fixture %s page %d overflows a single PDF page (%d lines > %.0f)"
                                    .formatted(classpathResource, pageNumber, lines.size(), maxLines));
                }

                PDPage page = new PDPage();
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.beginText();
                    cs.setFont(font, FONT_SIZE);
                    cs.setLeading(LEADING);
                    cs.newLineAtOffset(START_X, START_Y);
                    for (String line : lines) {
                        cs.showText(line);
                        cs.newLine();
                    }
                    cs.endText();
                }
            }
            doc.save(out);
            return out.toByteArray();
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to generate evaluation PDF from " + classpathResource, ex);
        }
    }

    /** Parses sequential {@code === PAGE N ===} sections from a UTF-8 classpath text fixture. */
    public static Map<Integer, String> parsePages(String classpathResource) {
        String content = readResource(classpathResource);
        String[] rawLines = content.replace("\r\n", "\n").replace("\r", "\n").split("\n", -1);

        Map<Integer, String> pages = new LinkedHashMap<>();
        int currentPage = 0;
        StringBuilder buffer = new StringBuilder();

        for (String line : rawLines) {
            Matcher matcher = PAGE_HEADER.matcher(line.trim());
            if (matcher.matches()) {
                if (currentPage > 0) {
                    pages.put(currentPage, buffer.toString().trim());
                    buffer.setLength(0);
                }
                int nextPage = Integer.parseInt(matcher.group(1));
                if (nextPage != currentPage + 1) {
                    throw new IllegalStateException(
                            "Non-sequential page marker in %s: expected %d but found %d"
                                    .formatted(classpathResource, currentPage + 1, nextPage));
                }
                currentPage = nextPage;
            } else if (currentPage > 0) {
                buffer.append(line).append('\n');
            } else if (!line.isBlank()) {
                throw new IllegalStateException(
                        "Unexpected text before first === PAGE 1 === marker in " + classpathResource);
            }
        }
        if (currentPage > 0) {
            pages.put(currentPage, buffer.toString().trim());
        }
        if (pages.isEmpty()) {
            throw new IllegalStateException("No page sections found in " + classpathResource);
        }
        return pages;
    }

    private static List<String> wrapParagraphs(String pageText) {
        List<String> lines = new ArrayList<>();
        String[] rawLines = pageText.split("\n", -1);
        for (String rawLine : rawLines) {
            String trimmed = rawLine.trim();
            if (trimmed.isEmpty()) {
                lines.add("");
                continue;
            }
            String[] words = trimmed.split("\\s+");
            StringBuilder current = new StringBuilder();
            for (String word : words) {
                if (current.isEmpty()) {
                    current.append(word);
                } else if (current.length() + 1 + word.length() <= MAX_LINE_CHARS) {
                    current.append(' ').append(word);
                } else {
                    lines.add(current.toString());
                    current.setLength(0);
                    current.append(word);
                }
            }
            if (!current.isEmpty()) {
                lines.add(current.toString());
            }
        }
        return lines;
    }

    private static String readResource(String classpathResource) {
        try (InputStream in = EvalCorpusGenerator.class.getClassLoader().getResourceAsStream(classpathResource)) {
            if (in == null) {
                throw new IllegalStateException("Missing evaluation corpus resource: " + classpathResource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to read evaluation corpus resource: " + classpathResource, ex);
        }
    }
}
