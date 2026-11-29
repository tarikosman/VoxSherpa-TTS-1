package com.CodeBySonu.VoxSherpa;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AudioEmotionHelper {

    private static final Random random = new Random();

    // Minimum clause size required on both sides of a mid-sentence punctuation mark
    // (comma or ellipsis) before splitting it into separate TTS calls. Sending tiny,
    // bare fragments such as "And" or "of course" to Piper/VITS causes duration
    // predictor collapse and multi-second phonetic gibberish.
    static final int MIN_CLAUSE_WORDS = 4;
    static final int MIN_CLAUSE_ALNUM = 18;
    static final int MIN_CLAUSE_IDEOGRAPHIC = 8;

    private static final Set<String> COMMON_ABBREVIATIONS = new HashSet<>(Arrays.asList(
            "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "mt", "ft",
            "vs", "etc", "inc", "ltd", "corp", "co", "gen", "gov", "sen",
            "rep", "rev", "hon", "pres", "vol", "no", "fig", "est", "approx",
            "dept", "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep",
            "sept", "oct", "nov", "dec"
    ));

    // Static flag to track if a speaker change happened
    private static volatile boolean speakerGapTriggered = false;

    public static void triggerSpeakerGap() {
        speakerGapTriggered = true;
    }

    // ==========================================
    // 1. EmotionProfile & Segment Model
    // ==========================================
    public static class EmotionProfile {
        public float volume;
        public float speed;
        public float pitch;
        public int attackTimeMs;

        public EmotionProfile(float volume, float speed, float pitch, int attackTimeMs) {
            this.volume = volume;
            this.speed = speed;
            this.pitch = pitch;
            this.attackTimeMs = attackTimeMs;
        }
    }

    public static final class Segment {
        public final String text;
        public final EmotionProfile profile;
        public final int baseSilenceMs;

        private Segment(String text, EmotionProfile profile, int baseSilenceMs) {
            this.text = text;
            this.profile = profile;
            this.baseSilenceMs = baseSilenceMs;
        }

        public static Segment speech(String text, EmotionProfile profile) {
            return new Segment(text, profile, 0);
        }

        public static Segment silence(int baseSilenceMs, EmotionProfile profile) {
            return new Segment(null, profile, baseSilenceMs);
        }

        public boolean isSilence() {
            return text == null;
        }
    }

    @FunctionalInterface
    public interface PcmSynthesizer {
        byte[] synthesize(String text, float speed, float pitch);
    }

    // Retrieves the active sample rate safely without using global static state
    private static int getActiveSampleRate() {
        if (KokoroEngine.getInstance().isReady()) {
            int sr = KokoroEngine.getInstance().getSampleRate();
            return sr > 0 ? sr : 24000;
        } else if (VoiceEngine.getInstance().isReady()) {
            int sr = VoiceEngine.getInstance().getSampleRate();
            return sr > 0 ? sr : 22050;
        }
        return 24000; // Default fallback
    }

    // ==========================================
    // 2. Sentence Splitting & Segment Planning
    // ==========================================

    /**
     * Splits input text into sentences at line breaks and terminal punctuation
     * without breaking inside abbreviations/initialisms (e.g. "U.S.", "Dr.", "e.g.")
     * or numbers/decimals (e.g. "3.14").
     */
    public static List<String> splitIntoSentences(String text) {
        List<String> sentences = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) {
            return sentences;
        }

        int len = text.length();
        int start = 0;
        int i = 0;

        while (i < len) {
            char c = text.charAt(i);

            if (c == '\n' || c == '\r') {
                String chunk = text.substring(start, i).trim();
                if (!chunk.isEmpty()) {
                    sentences.add(chunk);
                }
                while (i < len && Character.isWhitespace(text.charAt(i))) {
                    i++;
                }
                start = i;
                continue;
            }

            if (c == '.' || c == '!' || c == '?' || c == '।') {
                int punctStart = i;
                int punctEnd = i + 1;
                if (c == '.') {
                    while (punctEnd < len && text.charAt(punctEnd) == '.') {
                        punctEnd++;
                    }
                } else if (c == '!' || c == '?') {
                    while (punctEnd < len && (text.charAt(punctEnd) == '!' || text.charAt(punctEnd) == '?')) {
                        punctEnd++;
                    }
                }

                int extendedEnd = consumeClosingWrappers(text, punctEnd);
                boolean atEnd = extendedEnd >= len;
                boolean followedByWhitespace = !atEnd && Character.isWhitespace(text.charAt(extendedEnd));

                boolean isEllipsis = (c == '.' && (punctEnd - punctStart) > 1);
                boolean splitHere = false;

                if (atEnd || followedByWhitespace) {
                    if (isEllipsis) {
                        // Only split on ellipsis at a hard line break or when followed by a capitalized new sentence
                        // AND the text before the ellipsis is already a substantial clause.
                        int nextNonWs = skipWhitespace(text, extendedEnd);
                        String before = text.substring(start, extendedEnd).trim();
                        if (nextNonWs < len && Character.isUpperCase(text.charAt(nextNonWs)) && isSafeClauseLength(before)) {
                            splitHere = true;
                        }
                    } else if (c == '.') {
                        if (atEnd || !isAbbreviationBeforeDot(text, punctStart)) {
                            splitHere = true;
                        }
                    } else {
                        splitHere = true;
                    }
                }

                if (splitHere) {
                    String chunk = text.substring(start, extendedEnd).trim();
                    if (!chunk.isEmpty()) {
                        sentences.add(chunk);
                    }
                    i = skipWhitespace(text, extendedEnd);
                    start = i;
                    continue;
                }

                i = punctEnd;
                continue;
            }

            i++;
        }

        if (start < len) {
            String tail = text.substring(start).trim();
            if (!tail.isEmpty()) {
                sentences.add(tail);
            }
        }

        return sentences;
    }

    /**
     * Plans the sequence of speech chunks and punctuation silences for a single input
     * string while preserving punctuation on spoken text and preventing short-fragment
     * splits that destabilize neural TTS models (especially Piper/VITS).
     */
    public static List<Segment> planSegments(
            String inputText,
            boolean isPunctOn,
            boolean isEmotionOn,
            float baseSpeed,
            float basePitch,
            float baseVolume
    ) {
        List<Segment> segments = new ArrayList<>();
        if (inputText == null || inputText.trim().isEmpty()) {
            return segments;
        }

        EmotionProfile currentProfile = new EmotionProfile(baseVolume, baseSpeed, basePitch, 1500);

        if (!isPunctOn && !isEmotionOn) {
            String trimmed = inputText.trim();
            if (containsSpeakableContent(trimmed)) {
                segments.add(Segment.speech(trimmed, currentProfile));
            }
            return segments;
        }

        String regex;
        if (isPunctOn && isEmotionOn) {
            regex = "(\\[[a-zA-Z]*\\]|\\.\\.\\.|[!?]+|[.,।])";
        } else if (isEmotionOn) {
            regex = "(\\[[a-zA-Z]*\\])";
        } else {
            regex = "(\\.\\.\\.|[!?]+|[.,।])";
        }

        Pattern pattern = Pattern.compile(regex);
        Matcher matcher = pattern.matcher(inputText);

        StringBuilder buffer = new StringBuilder();
        int lastEnd = 0;

        while (matcher.find()) {
            int tokenStart = matcher.start();
            int tokenEnd = matcher.end();

            // Skip matches that were already consumed as part of closing wrappers
            if (tokenStart < lastEnd) {
                continue;
            }

            String token = matcher.group();

            if (isEmotionOn && token.startsWith("[")) {
                buffer.append(inputText, lastEnd, tokenStart);
                String pending = buffer.toString().trim();
                if (containsSpeakableContent(pending)) {
                    segments.add(Segment.speech(pending, currentProfile));
                }
                buffer.setLength(0);
                currentProfile = profileForTag(token, baseVolume, baseSpeed, basePitch);
                lastEnd = tokenEnd;
                continue;
            }

            // Punctuation handling (only reached when isPunctOn == true)
            int extendedEnd = consumeClosingWrappers(inputText, tokenEnd);
            boolean atEnd = extendedEnd >= inputText.length();
            boolean followedByWhitespace = !atEnd && Character.isWhitespace(inputText.charAt(extendedEnd));

            boolean isMidSentencePunct = ",".equals(token) || "...".equals(token);
            boolean isDot = ".".equals(token);

            // Never split inside numbers ("1,000", "3.14"), filenames ("example.txt"),
            // or inline dots ("U.S.") that aren't followed by whitespace or end-of-text.
            if ((isDot || ",".equals(token)) && !atEnd && !followedByWhitespace) {
                buffer.append(inputText, lastEnd, tokenEnd);
                lastEnd = tokenEnd;
                continue;
            }

            String upcomingInSentence = upcomingBeforeNextBreak(inputText, extendedEnd, isEmotionOn);
            boolean hasUpcomingText = containsSpeakableContent(upcomingInSentence);

            // Never split on an abbreviation/initialism period ("U.S. Virgin Islands", "Dr. Smith")
            // when more text follows.
            if (isDot && hasUpcomingText && isAbbreviationBeforeDot(inputText, tokenStart)) {
                buffer.append(inputText, lastEnd, tokenEnd);
                lastEnd = tokenEnd;
                continue;
            }

            String candidate = (buffer.toString() + inputText.substring(lastEnd, extendedEnd)).trim();

            // For mid-sentence pauses (commas and ellipses), only split into separate
            // synthesis calls when BOTH the accumulated clause and the remaining text in
            // the current sentence/section are long enough for stable TTS synthesis.
            // Otherwise keep the punctuation in-band so the TTS frontend handles the pause naturally.
            if (isMidSentencePunct && hasUpcomingText) {
                if (!isSafeClauseLength(candidate) || !isSafeClauseLength(upcomingInSentence)) {
                    buffer.append(inputText, lastEnd, extendedEnd);
                    lastEnd = extendedEnd;
                    continue;
                }
            }

            if (containsSpeakableContent(candidate)) {
                segments.add(Segment.speech(candidate, currentProfile));
            }
            buffer.setLength(0);

            int baseSilenceMs = baseSilenceMsForPunctuation(token);
            if (baseSilenceMs > 0) {
                segments.add(Segment.silence(baseSilenceMs, currentProfile));
            }

            lastEnd = extendedEnd;
        }

        if (lastEnd < inputText.length()) {
            buffer.append(inputText, lastEnd, inputText.length());
        }
        String remaining = buffer.toString().trim();
        if (containsSpeakableContent(remaining)) {
            segments.add(Segment.speech(remaining, currentProfile));
        }

        return segments;
    }

    // ==========================================
    // 3. Main Processing Method
    // ==========================================
    public static byte[] processAndGenerate(
            String inputText,
            boolean isPunctOn,
            boolean isEmotionOn,
            float baseSpeed,
            float basePitch,
            float baseVolume,
            float silenceScaleUI
    ) {
        int activeSampleRate = getActiveSampleRate();
        PcmSynthesizer defaultSynthesizer = (text, speed, pitch) -> {
            if (KokoroEngine.getInstance().isReady()) {
                return KokoroEngine.getInstance().generateAudioPCM(text, speed, pitch);
            } else if (VoiceEngine.getInstance().isReady()) {
                return VoiceEngine.getInstance().generateAudioPCM(text, speed, pitch);
            }
            return null;
        };
        return processAndGenerate(
                inputText,
                isPunctOn,
                isEmotionOn,
                baseSpeed,
                basePitch,
                baseVolume,
                silenceScaleUI,
                activeSampleRate,
                defaultSynthesizer
        );
    }

    public static byte[] processAndGenerate(
            String inputText,
            boolean isPunctOn,
            boolean isEmotionOn,
            float baseSpeed,
            float basePitch,
            float baseVolume,
            float silenceScaleUI,
            int activeSampleRate,
            PcmSynthesizer synthesizer
    ) {
        if (synthesizer == null) {
            return null;
        }
        int safeSampleRate = activeSampleRate > 0 ? activeSampleRate : 24000;

        try (ByteArrayOutputStream finalAudioStream = new ByteArrayOutputStream()) {
            float localTargetVolume = baseVolume;
            int bytesPerSecond = safeSampleRate * 2;

            // 50% slider (0.5f) = 1.0x (normal behavior)
            float multiplier = silenceScaleUI * 2.0f;

            // --- SPEAKER CHANGE GAP LOGIC ---
            boolean applySpeakerGap = speakerGapTriggered;
            if (applySpeakerGap) {
                speakerGapTriggered = false;
                int baseSpeakerGapMs = 500;
                int gapMs = (int) (baseSpeakerGapMs * multiplier);

                if (gapMs > 0) {
                    finalAudioStream.write(createSilence(gapMs, bytesPerSecond));
                }
            }

            List<Segment> segments = planSegments(
                    inputText, isPunctOn, isEmotionOn, baseSpeed, basePitch, baseVolume
            );

            for (Segment segment : segments) {
                if (!segment.isSilence()) {
                    byte[] chunkAudio = generateWithSynthesizer(
                            segment.text, segment.profile, localTargetVolume, safeSampleRate, synthesizer
                    );
                    if (chunkAudio != null && chunkAudio.length > 0) {
                        finalAudioStream.write(chunkAudio);
                    }
                    localTargetVolume = segment.profile.volume;
                } else {
                    int silenceMs = computeSilenceMs(segment.baseSilenceMs, multiplier, segment.profile.speed);
                    if (silenceMs > 0) {
                        finalAudioStream.write(createSilence(silenceMs, bytesPerSecond));
                    }
                }
            }

            return finalAudioStream.toByteArray();

        } catch (Exception e) {
            return null;
        }
    }

    // ==========================================
    // 4. Engine Connection & DSP Modification
    // ==========================================
    private static byte[] generateWithSynthesizer(
            String text,
            EmotionProfile profile,
            float startVol,
            int sampleRate,
            PcmSynthesizer synthesizer
    ) {
        byte[] rawPcm = synthesizer.synthesize(text, profile.speed, profile.pitch);
        if (rawPcm == null || rawPcm.length == 0) return null;

        // Skip processing if everything is default
        if (startVol == 1.0f && profile.volume == 1.0f) {
            return rawPcm;
        }

        // Work on a copy so caller-owned buffers are not mutated unexpectedly
        byte[] outputPcm = Arrays.copyOf(rawPcm, rawPcm.length);

        // --- LONG ATTACK ENVELOPE (Gradual Volume Shift) ---
        int totalSamples = outputPcm.length / 2;
        int transitionSamples = (sampleRate * profile.attackTimeMs) / 1000;

        transitionSamples = Math.min(transitionSamples, totalSamples);

        float volumeStep = 0f;
        if (transitionSamples > 0) {
            volumeStep = (profile.volume - startVol) / transitionSamples;
        }

        float currentVol = startVol;

        for (int i = 0; i + 1 < outputPcm.length; i += 2) {
            int lower = outputPcm[i] & 0xFF;
            int upper = outputPcm[i + 1] << 8;
            int sample = (short) (lower | upper);

            int sampleIndex = i / 2;
            if (sampleIndex < transitionSamples) {
                currentVol = startVol + (volumeStep * sampleIndex);
            } else {
                currentVol = profile.volume;
            }

            sample = (int) (sample * currentVol);

            if (sample > 32767) sample = 32767;
            if (sample < -32768) sample = -32768;

            outputPcm[i] = (byte) (sample & 0xFF);
            outputPcm[i + 1] = (byte) ((sample >> 8) & 0xFF);
        }

        return outputPcm;
    }

    // ==========================================
    // 5. Internal Text & Timing Helpers
    // ==========================================
    private static EmotionProfile profileForTag(String token, float baseVolume, float baseSpeed, float basePitch) {
        String tag = token.toLowerCase(Locale.US);
        switch (tag) {
            case "[whispers]":
            case "[whisper]":
                return new EmotionProfile(0.65f, baseSpeed * 0.95f, basePitch * 1.05f, 2500);
            case "[angry]":
                return new EmotionProfile(1.15f, baseSpeed * 1.05f, basePitch * 0.95f, 1500);
            case "[sad]":
                return new EmotionProfile(0.80f, baseSpeed * 0.92f, basePitch * 0.98f, 2500);
            case "[sarcastically]":
            case "[sarcastic]":
                return new EmotionProfile(1.0f, baseSpeed * 1.02f, basePitch * 0.95f, 1500);
            case "[giggles]":
            case "[giggle]":
                return new EmotionProfile(1.10f, baseSpeed * 1.05f, basePitch * 1.10f, 1000);
            case "[normal]":
            case "[]":
            default:
                return new EmotionProfile(baseVolume, baseSpeed, basePitch, 1500);
        }
    }

    private static int baseSilenceMsForPunctuation(String token) {
        if ("...".equals(token)) return 450;
        if (",".equals(token)) return 150;
        if (".".equals(token) || "।".equals(token)) return 300;
        if (token.indexOf('?') >= 0) return 250;
        if (token.indexOf('!') >= 0) return 200;
        return 0;
    }

    private static int computeSilenceMs(int baseSilenceMs, float multiplier, float speed) {
        if (baseSilenceMs <= 0) return 0;
        int scaled = (int) (baseSilenceMs * multiplier);
        if (scaled <= 0) return 0;
        if (speed > 0f) {
            scaled = (int) (scaled / speed);
        }
        int jitterRange = (int) (scaled * 0.10f);
        int finalSilenceMs = scaled;
        if (jitterRange > 0) {
            finalSilenceMs += (random.nextInt(jitterRange * 2) - jitterRange);
        }
        return Math.max(0, finalSilenceMs);
    }

    private static int consumeClosingWrappers(String text, int index) {
        int i = index;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '"' || c == '\'' || c == '”' || c == '’' || c == ')' || c == ']' || c == '}') {
                i++;
            } else {
                break;
            }
        }
        return i;
    }

    private static int skipWhitespace(String text, int index) {
        int i = index;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i;
    }

    /**
     * Returns the substring from {@code fromIndex} up to the next hard sentence boundary
     * or emotion tag (whichever comes first), so comma-split lookahead does not borrow
     * length from a following sentence or a different emotion segment.
     */
    private static String upcomingBeforeNextBreak(String text, int fromIndex, boolean isEmotionOn) {
        int len = text.length();
        int i = skipWhitespace(text, fromIndex);
        int start = i;

        while (i < len) {
            char c = text.charAt(i);
            if (isEmotionOn && c == '[') {
                int close = text.indexOf(']', i + 1);
                if (close > i) {
                    String inner = text.substring(i + 1, close);
                    if (inner.matches("[a-zA-Z]*")) {
                        break;
                    }
                }
            }
            if (c == '\n' || c == '\r') {
                break;
            }
            if (c == '!' || c == '?' || c == '।') {
                int end = i + 1;
                while (end < len && (text.charAt(end) == '!' || text.charAt(end) == '?')) {
                    end++;
                }
                i = consumeClosingWrappers(text, end);
                break;
            }
            if (c == '.') {
                int end = i + 1;
                while (end < len && text.charAt(end) == '.') {
                    end++;
                }
                boolean isEllipsis = (end - i) > 1;
                int wrappedEnd = consumeClosingWrappers(text, end);
                boolean atEnd = wrappedEnd >= len;
                boolean followedByWs = !atEnd && Character.isWhitespace(text.charAt(wrappedEnd));
                if (!isEllipsis && (atEnd || (followedByWs && !isAbbreviationBeforeDot(text, i)))) {
                    i = wrappedEnd;
                    break;
                }
                i = end;
                continue;
            }
            i++;
        }

        return text.substring(start, i).trim();
    }

    static boolean isAbbreviationBeforeDot(String text, int dotIndex) {
        if (dotIndex <= 0) return false;

        int tokenStart = dotIndex - 1;
        while (tokenStart >= 0) {
            char c = text.charAt(tokenStart);
            if (Character.isWhitespace(c) || c == '"' || c == '\'' || c == '“' || c == '‘' || c == '(' || c == '[') {
                break;
            }
            tokenStart--;
        }
        String token = text.substring(tokenStart + 1, dotIndex);
        if (token.isEmpty()) return false;

        // Single-letter initial such as "J." or "U."
        if (token.length() == 1 && Character.isLetter(token.charAt(0))) {
            return true;
        }

        // Dotted initialisms / abbreviations such as "U.S", "U.S.A", "e.g", "i.e", "a.m", "Ph.D"
        if (token.indexOf('.') >= 0) {
            String[] parts = token.split("\\.");
            if (parts.length > 0) {
                boolean allShortAlpha = true;
                for (String p : parts) {
                    if (p.isEmpty() || p.length() > 2) {
                        allShortAlpha = false;
                        break;
                    }
                    for (int k = 0; k < p.length(); k++) {
                        if (!Character.isLetter(p.charAt(k))) {
                            allShortAlpha = false;
                            break;
                        }
                    }
                    if (!allShortAlpha) break;
                }
                if (allShortAlpha) return true;
            }
        }

        return COMMON_ABBREVIATIONS.contains(token.toLowerCase(Locale.US));
    }

    static boolean containsSpeakableContent(String text) {
        if (text == null || text.isEmpty()) return false;
        for (int i = 0; i < text.length(); i++) {
            if (Character.isLetterOrDigit(text.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    static boolean isSafeClauseLength(String text) {
        if (text == null || text.isEmpty()) return false;

        int alnumCount = 0;
        int ideographicCount = 0;
        int wordCount = 0;
        boolean inWord = false;

        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);

            if (Character.isIdeographic(cp)) {
                ideographicCount++;
            }
            if (Character.isLetterOrDigit(cp)) {
                alnumCount++;
                if (!inWord) {
                    wordCount++;
                    inWord = true;
                }
            } else if (cp != '\'' && cp != '’' && cp != '-') {
                inWord = false;
            }
        }

        if (ideographicCount >= MIN_CLAUSE_IDEOGRAPHIC) {
            return true;
        }
        return wordCount >= MIN_CLAUSE_WORDS && alnumCount >= MIN_CLAUSE_ALNUM;
    }

    // Creates an array filled with Zeros to physically stop the speaker
    private static byte[] createSilence(int durationMs, int bytesPerSecond) {
        if (durationMs <= 0) return new byte[0];
        int bytesNeeded = (bytesPerSecond * durationMs) / 1000;
        // Ensure even number of bytes for 16-bit alignment
        if (bytesNeeded % 2 != 0) bytesNeeded++;
        return new byte[bytesNeeded];
    }
}
