package com.CodeBySonu.VoxSherpa;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

/**
 * Verifies sentence splitting, Smart Punctuation chunking, and Emotion Tag parsing
 * in {@link AudioEmotionHelper}. Specifically guards against splitting short
 * comma-separated clauses (like "And, of course, ...") or abbreviations ("U.S.")
 * into tiny unpunctuated fragments that cause Piper/VITS gibberish hallucinations.
 */
public class AudioEmotionHelperTest {

    // Synthetic passage exercising leading short comma-separated clauses ("And, of course, ..."),
    // multiple longer comma-separated clauses, and a mid-sentence dotted initialism ("U.S.").
    private static final String SAMPLE_PASSAGE =
            "And, of course, we can build a wide range of tools. "
            + "Whenever I sit down to write code, I also like to spend my time and energy "
            + "on projects that help people, from improving offline voice engines to "
            + "shipping reliable software for users across the U.S. Pacific Northwest.";

    private static List<String> speechTexts(List<AudioEmotionHelper.Segment> segments) {
        List<String> out = new ArrayList<>();
        for (AudioEmotionHelper.Segment seg : segments) {
            if (!seg.isSilence()) {
                out.add(seg.text);
            }
        }
        return out;
    }

    private static List<Integer> silenceDurations(List<AudioEmotionHelper.Segment> segments) {
        List<Integer> out = new ArrayList<>();
        for (AudioEmotionHelper.Segment seg : segments) {
            if (seg.isSilence()) {
                out.add(seg.baseSilenceMs);
            }
        }
        return out;
    }

    @Test
    public void splitIntoSentences_preservesUsAbbreviationInPassage() {
        List<String> sentences = AudioEmotionHelper.splitIntoSentences(SAMPLE_PASSAGE);

        assertEquals(2, sentences.size());
        assertEquals("And, of course, we can build a wide range of tools.", sentences.get(0));
        assertEquals(
                "Whenever I sit down to write code, I also like to spend my time and energy "
                + "on projects that help people, from improving offline voice engines to "
                + "shipping reliable software for users across the U.S. Pacific Northwest.",
                sentences.get(1)
        );
    }

    @Test
    public void samplePassage_emotionTagsOnly_doesNotSplitOnPunctuationOrStripIt() {
        List<String> sentences = AudioEmotionHelper.splitIntoSentences(SAMPLE_PASSAGE);
        List<String> synthesized = new ArrayList<>();

        for (String sentence : sentences) {
            byte[] pcm = AudioEmotionHelper.processAndGenerate(
                    sentence,
                    /* isPunctOn= */ false,
                    /* isEmotionOn= */ true,
                    1.0f,
                    1.0f,
                    1.0f,
                    0.2f,
                    22050,
                    (text, speed, pitch) -> {
                        synthesized.add(text);
                        return new byte[] {1, 0, 2, 0};
                    }
            );
            assertNotNull(pcm);
            assertEquals(4, pcm.length);
        }

        assertEquals(
                Arrays.asList(
                        "And, of course, we can build a wide range of tools.",
                        "Whenever I sit down to write code, I also like to spend my time and energy "
                        + "on projects that help people, from improving offline voice engines to "
                        + "shipping reliable software for users across the U.S. Pacific Northwest."
                ),
                synthesized
        );
    }

    @Test
    public void samplePassage_smartPunctuation_keepsLeadingShortCommasIntactAndPreservesPunctuation() {
        List<String> sentences = AudioEmotionHelper.splitIntoSentences(SAMPLE_PASSAGE);

        // First sentence ("And, of course, we can build a wide range of tools.") must NEVER
        // be split into tiny fragments like "And" or "of course".
        List<AudioEmotionHelper.Segment> firstSegments = AudioEmotionHelper.planSegments(
                sentences.get(0),
                /* isPunctOn= */ true,
                /* isEmotionOn= */ false,
                1.0f,
                1.0f,
                1.0f
        );
        assertEquals(
                Arrays.asList("And, of course, we can build a wide range of tools."),
                speechTexts(firstSegments)
        );
        assertEquals(Arrays.asList(300), silenceDurations(firstSegments));

        // Second sentence splits only at substantial clauses, keeps punctuation, and
        // never splits inside "U.S. Pacific Northwest.".
        List<AudioEmotionHelper.Segment> secondSegments = AudioEmotionHelper.planSegments(
                sentences.get(1),
                /* isPunctOn= */ true,
                /* isEmotionOn= */ false,
                1.0f,
                1.0f,
                1.0f
        );
        assertEquals(
                Arrays.asList(
                        "Whenever I sit down to write code,",
                        "I also like to spend my time and energy on projects that help people,",
                        "from improving offline voice engines to shipping reliable software for users across the U.S. Pacific Northwest."
                ),
                speechTexts(secondSegments)
        );
        assertEquals(Arrays.asList(150, 150, 300), silenceDurations(secondSegments));
    }

    @Test
    public void samplePassage_bothSmartPunctAndEmotionTagsEnabled_producesIdenticalSafeChunks() {
        List<String> sentences = AudioEmotionHelper.splitIntoSentences(SAMPLE_PASSAGE);
        List<String> synthesized = new ArrayList<>();

        for (String sentence : sentences) {
            byte[] pcm = AudioEmotionHelper.processAndGenerate(
                    sentence,
                    /* isPunctOn= */ true,
                    /* isEmotionOn= */ true,
                    1.0f,
                    1.0f,
                    1.0f,
                    0.5f,
                    22050,
                    (text, speed, pitch) -> {
                        synthesized.add(text);
                        return new byte[] {10, 0, 20, 0};
                    }
            );
            assertNotNull(pcm);
            // Must include both synthesized speech bytes and even-aligned silence bytes
            assertTrue(pcm.length > 4);
            assertEquals(0, pcm.length % 2);
        }

        assertEquals(
                Arrays.asList(
                        "And, of course, we can build a wide range of tools.",
                        "Whenever I sit down to write code,",
                        "I also like to spend my time and energy on projects that help people,",
                        "from improving offline voice engines to shipping reliable software for users across the U.S. Pacific Northwest."
                ),
                synthesized
        );
    }

    @Test
    public void smartPunctuation_doesNotOrphanShortTrailingClauseBeforeNextSentence() {
        String text = "We went to the grocery store yesterday afternoon, too. Then we walked home together.";
        List<AudioEmotionHelper.Segment> segments = AudioEmotionHelper.planSegments(
                text, true, false, 1.0f, 1.0f, 1.0f
        );

        assertEquals(
                Arrays.asList(
                        "We went to the grocery store yesterday afternoon, too.",
                        "Then we walked home together."
                ),
                speechTexts(segments)
        );
        assertEquals(Arrays.asList(300, 300), silenceDurations(segments));
    }

    @Test
    public void smartPunctuation_doesNotSplitNumbersDecimalsAbbreviationsOrLeaveLoneQuotes() {
        String text = "\"Dr. Smith paid $1,250.50 at 3.14 p.m. in the U.S. yesterday.\"";
        List<AudioEmotionHelper.Segment> segments = AudioEmotionHelper.planSegments(
                text, true, false, 1.0f, 1.0f, 1.0f
        );

        assertEquals(
                Arrays.asList("\"Dr. Smith paid $1,250.50 at 3.14 p.m. in the U.S. yesterday.\""),
                speechTexts(segments)
        );
        assertEquals(Arrays.asList(300), silenceDurations(segments));
    }

    @Test
    public void emotionTags_switchProfilesWhileKeepingPunctuationIntact() {
        String text = "[whispers] And, of course, we can build a wide range of tools. [angry] Stop right there!";
        List<AudioEmotionHelper.Segment> segments = AudioEmotionHelper.planSegments(
                text, /* isPunctOn= */ false, /* isEmotionOn= */ true, 1.0f, 1.0f, 1.0f
        );

        assertEquals(2, segments.size());
        assertEquals("And, of course, we can build a wide range of tools.", segments.get(0).text);
        assertEquals(0.65f, segments.get(0).profile.volume, 0.001f);
        assertEquals(0.95f, segments.get(0).profile.speed, 0.001f);
        assertEquals(1.05f, segments.get(0).profile.pitch, 0.001f);

        assertEquals("Stop right there!", segments.get(1).text);
        assertEquals(1.15f, segments.get(1).profile.volume, 0.001f);
        assertEquals(1.05f, segments.get(1).profile.speed, 0.001f);
        assertEquals(0.95f, segments.get(1).profile.pitch, 0.001f);
    }

    @Test
    public void smartPunctuationOnly_preservesLiteralBracketedText() {
        String text = "See [note] for further details.";
        List<AudioEmotionHelper.Segment> segments = AudioEmotionHelper.planSegments(
                text, /* isPunctOn= */ true, /* isEmotionOn= */ false, 1.0f, 1.0f, 1.0f
        );

        assertEquals(Arrays.asList("See [note] for further details."), speechTexts(segments));
    }

    @Test
    public void processAndGenerate_appliesVolumeEnvelopeWithoutMutatingInputBuffer() {
        byte[] engineBuffer = new byte[] {(byte) 0xE8, 0x03, (byte) 0xE8, 0x03}; // two samples of +1000
        byte[] snapshot = Arrays.copyOf(engineBuffer, engineBuffer.length);

        byte[] result = AudioEmotionHelper.processAndGenerate(
                "[whispers] And, of course, we can build a wide range of tools.",
                false,
                true,
                1.0f,
                1.0f,
                1.0f,
                0.2f,
                22050,
                (text, speed, pitch) -> engineBuffer
        );

        assertNotNull(result);
        assertEquals(4, result.length);
        assertTrue(Arrays.equals(snapshot, engineBuffer));
        assertFalse(result == engineBuffer);
    }
}
