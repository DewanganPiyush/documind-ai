package com.documind.rag;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * Deterministic prompt assembler for grounded RAG Q&A (docs/rag-implementation.md §4.3, §4.4, §9.1 PI-3).
 *
 * <p>Treats retrieved document chunks, conversation history, and the user question as untrusted data. Neutralises
 * XML-like delimiter sequences case-insensitively before assembling the prompt, enforces the configured character
 * budget strictly in retrieval relevance order, numbers included chunks {@code 1..m}, injects the internal canary
 * token into the system prompt only, and leaves {@code ChatOptions} unset (no tool callbacks registered).
 */
@Component
public class PromptBuilder {

    public static final String SYSTEM_PROMPT_RESOURCE = "prompts/rag-system.st";
    static final String CANARY_PLACEHOLDER = "{canaryToken}";
    static final String TRUNCATION_SUFFIX = "... [truncated]";
    static final int MAX_DOCUMENT_NAME_ATTR_CHARS = 120;

    private static final String CONTEXT_OPEN = "<context>\n";
    private static final String CONTEXT_CLOSE = "\n</context>";

    // Matches XML-like structural tags (with optional whitespace, closing slash, attributes, or missing '>')
    // case-insensitively while leaving ordinary prose such as "a < b" intact.
    private static final Pattern DELIMITER_TAG_PATTERN = Pattern.compile(
            "(?i)<(\\s*/?\\s*(?:context|chunk|history|turn|question|system|instructions|prompt)\\b[^<>]*)(>?)");

    private final RagProperties ragProperties;
    private final String renderedSystemPrompt;

    @Autowired
    public PromptBuilder(RagProperties ragProperties) {
        this(ragProperties, loadSystemPromptTemplate());
    }

    PromptBuilder(RagProperties ragProperties, String systemPromptTemplate) {
        this.ragProperties = Objects.requireNonNull(ragProperties, "ragProperties must not be null");
        Objects.requireNonNull(systemPromptTemplate, "systemPromptTemplate must not be null");
        if (!systemPromptTemplate.contains(CANARY_PLACEHOLDER)) {
            throw new IllegalStateException(
                    "System prompt template " + SYSTEM_PROMPT_RESOURCE + " must contain " + CANARY_PLACEHOLDER);
        }
        // Literal replacement avoids regex special-character issues ($ or \) in configured canary tokens.
        this.renderedSystemPrompt = systemPromptTemplate.replace(CANARY_PLACEHOLDER, ragProperties.canaryToken());
    }

    /**
     * Builds a grounded Spring AI {@link Prompt} without mutating {@code chunks}, {@code history}, or their elements.
     */
    public BuiltPrompt build(List<RetrievedChunk> chunks, List<ChatTurn> history, String question) {
        Objects.requireNonNull(chunks, "chunks must not be null");
        if (chunks.isEmpty()) {
            throw new IllegalArgumentException("chunks must not be empty");
        }
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("question must not be null or blank");
        }

        int maxContextChars = ragProperties.maxContextChars();
        List<RetrievedChunk> includedChunks = new ArrayList<>();
        StringBuilder contextBody = new StringBuilder();
        boolean firstChunkTruncated = false;

        int overhead = CONTEXT_OPEN.length() + CONTEXT_CLOSE.length();
        for (int i = 0; i < chunks.size(); i++) {
            RetrievedChunk chunk = Objects.requireNonNull(chunks.get(i), "chunk at index " + i + " must not be null");
            int chunkNumber = i + 1;
            String header = formatChunkHeader(chunkNumber, chunk);
            String footer = "\n</chunk>";
            String neutralisedContent = neutraliseDelimiters(chunk.content());
            String separator = i == 0 ? "" : "\n";

            int projectedLength = overhead + contextBody.length() + separator.length()
                    + header.length() + neutralisedContent.length() + footer.length();

            if (projectedLength <= maxContextChars) {
                contextBody.append(separator).append(header).append(neutralisedContent).append(footer);
                includedChunks.add(chunk);
                continue;
            }

            if (i == 0) {
                // Highest-ranked chunk alone exceeds the budget: truncate explicitly so context stays non-empty
                // and strictly within maxContextChars.
                int availableForContent = maxContextChars - (overhead + header.length() + footer.length());
                String truncated = truncateToFit(neutralisedContent, availableForContent);
                contextBody.append(header).append(truncated).append(footer);
                includedChunks.add(chunk);
                firstChunkTruncated = true;
            }
            // Stop at the first chunk that does not fit to preserve relevance ordering and avoid middle truncation.
            break;
        }

        String contextBlock = CONTEXT_OPEN + contextBody + CONTEXT_CLOSE;
        String historyBlock = buildHistoryBlock(history);

        StringBuilder userMessage = new StringBuilder(contextBlock.length() + historyBlock.length() + question.length() + 64);
        userMessage.append(contextBlock);
        if (!historyBlock.isEmpty()) {
            userMessage.append("\n\n").append(historyBlock);
        }
        userMessage.append("\n\n<question>\n")
                .append(neutraliseDelimiters(question.trim()))
                .append("\n</question>");

        Prompt prompt = new Prompt(List.of(
                new SystemMessage(renderedSystemPrompt),
                new UserMessage(userMessage.toString())));

        return new BuiltPrompt(prompt, includedChunks, firstChunkTruncated, contextBlock.length());
    }

    /**
     * Neutralises XML-like structural delimiter tags case-insensitively by rewriting {@code <...>} to {@code [...]}.
     * Uses manual {@link StringBuilder} appending so {@code $} and {@code \} in document text are preserved verbatim.
     */
    static String neutraliseDelimiters(String input) {
        if (input == null || input.isEmpty() || input.indexOf('<') < 0) {
            return input == null ? "" : input;
        }
        Matcher matcher = DELIMITER_TAG_PATTERN.matcher(input);
        if (!matcher.find()) {
            return input;
        }
        StringBuilder result = new StringBuilder(input.length());
        int lastEnd = 0;
        do {
            result.append(input, lastEnd, matcher.start());
            result.append('[').append(matcher.group(1));
            if (!matcher.group(2).isEmpty()) {
                result.append(']');
            }
            lastEnd = matcher.end();
        } while (matcher.find());
        result.append(input, lastEnd, input.length());
        return result.toString();
    }

    private String buildHistoryBlock(List<ChatTurn> history) {
        int maxHistory = ragProperties.maxHistoryMessages();
        if (history == null || history.isEmpty() || maxHistory <= 0) {
            return "";
        }
        List<ChatTurn> usable = new ArrayList<>();
        for (ChatTurn turn : history) {
            if (turn != null && !turn.content().isBlank()) {
                usable.add(turn);
            }
        }
        if (usable.isEmpty()) {
            return "";
        }
        int start = Math.max(0, usable.size() - maxHistory);
        StringBuilder sb = new StringBuilder("<history>\n");
        for (int i = start; i < usable.size(); i++) {
            ChatTurn turn = usable.get(i);
            String role = turn.role().name().toLowerCase(Locale.ROOT);
            sb.append("<turn role=\"").append(role).append("\">")
                    .append(neutraliseDelimiters(turn.content().trim()))
                    .append("</turn>\n");
        }
        sb.append("</history>");
        return sb.toString();
    }

    private static String formatChunkHeader(int chunkNumber, RetrievedChunk chunk) {
        String documentLabel = sanitizeAttribute(chunk.documentName());
        String pages = chunk.pageStart() == chunk.pageEnd()
                ? Integer.toString(chunk.pageStart())
                : chunk.pageStart() + "-" + chunk.pageEnd();
        return "<chunk id=\"" + chunkNumber + "\" document=\"" + documentLabel + "\" pages=\"" + pages + "\">\n";
    }

    private static String sanitizeAttribute(String value) {
        String cleaned = value
                .replace('\r', ' ')
                .replace('\n', ' ')
                .replace('"', '\'')
                .replace('<', '[')
                .replace('>', ']')
                .trim();
        if (cleaned.length() <= MAX_DOCUMENT_NAME_ATTR_CHARS) {
            return cleaned;
        }
        return cleaned.substring(0, MAX_DOCUMENT_NAME_ATTR_CHARS - 3) + "...";
    }

    private static String truncateToFit(String text, int maxChars) {
        if (maxChars <= 0) {
            return "";
        }
        if (text.length() <= maxChars) {
            return text;
        }
        if (maxChars <= TRUNCATION_SUFFIX.length()) {
            return text.substring(0, maxChars);
        }
        int maxPrefix = maxChars - TRUNCATION_SUFFIX.length();
        int cut = maxPrefix;
        for (int i = maxPrefix; i > maxPrefix / 2; i--) {
            if (Character.isWhitespace(text.charAt(i - 1))) {
                cut = i - 1;
                break;
            }
        }
        return text.substring(0, cut).stripTrailing() + TRUNCATION_SUFFIX;
    }

    private static String loadSystemPromptTemplate() {
        ClassPathResource resource = new ClassPathResource(SYSTEM_PROMPT_RESOURCE);
        if (!resource.exists()) {
            throw new IllegalStateException("Missing required prompt template on classpath: " + SYSTEM_PROMPT_RESOURCE);
        }
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to read prompt template " + SYSTEM_PROMPT_RESOURCE, ex);
        }
    }

    /**
     * Assembled prompt together with the exact ordered subset of chunks included inside {@code <context>}.
     */
    public record BuiltPrompt(
            Prompt prompt,
            List<RetrievedChunk> includedChunks,
            boolean firstChunkTruncated,
            int contextChars) {

        public BuiltPrompt {
            Objects.requireNonNull(prompt, "prompt must not be null");
            Objects.requireNonNull(includedChunks, "includedChunks must not be null");
            includedChunks = List.copyOf(includedChunks);
            if (contextChars < 0) {
                throw new IllegalArgumentException("contextChars must be >= 0");
            }
        }
    }
}
