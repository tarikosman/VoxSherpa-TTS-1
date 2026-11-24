package com.CodeBySonu.VoxSherpa;

import static org.junit.Assert.assertEquals;

import java.io.File;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Covers the file-validation half of VoiceEngine.loadModel(). These checks run
 * before any Android or native sherpa-onnx call, so they are safe to exercise
 * on the JVM and they are the errors hidden behind the app's generic
 * "Failed to load model." snackbar.
 */
public class VoiceEngineTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void loadModel_rejectsMissingModelPath() {
        assertEquals(
            "Error: Model path is empty.",
            VoiceEngine.getInstance().loadModel(null, null, "/tmp/tokens.txt", "English", false)
        );
        assertEquals(
            "Error: Model path is empty.",
            VoiceEngine.getInstance().loadModel(null, "", "/tmp/tokens.txt", "English", false)
        );
    }

    @Test
    public void loadModel_rejectsMissingModelFile() {
        assertEquals(
            "Error: Model file missing.",
            VoiceEngine.getInstance().loadModel(null, "/does/not/exist/model.onnx", "/tmp/tokens.txt", "English", false)
        );
    }

    @Test
    public void loadModel_rejectsZeroLengthModelFile() throws Exception {
        File model = temp.newFile("model.onnx");

        assertEquals(
            "Error: Model file missing.",
            VoiceEngine.getInstance().loadModel(null, model.getAbsolutePath(), "/tmp/tokens.txt", "English", false)
        );
    }

    @Test
    public void loadModel_rejectsMissingTokensPath() throws Exception {
        File model = temp.newFile("model.onnx");
        java.nio.file.Files.write(model.toPath(), new byte[] {1, 2, 3});

        assertEquals(
            "Error: Tokens path is empty.",
            VoiceEngine.getInstance().loadModel(null, model.getAbsolutePath(), null, "English", false)
        );
    }

    @Test
    public void loadModel_rejectsMissingTokensFile() throws Exception {
        File model = temp.newFile("model.onnx");
        java.nio.file.Files.write(model.toPath(), new byte[] {1, 2, 3});

        assertEquals(
            "Error: Tokens file missing.",
            VoiceEngine.getInstance().loadModel(null, model.getAbsolutePath(), "/does/not/exist/tokens.txt", "English", false)
        );
    }

    @Test
    public void loadModel_rejectsZeroLengthTokensFile() throws Exception {
        File model = temp.newFile("model.onnx");
        File tokens = temp.newFile("tokens.txt");
        java.nio.file.Files.write(model.toPath(), new byte[] {1, 2, 3});

        assertEquals(
            "Error: Tokens file missing.",
            VoiceEngine.getInstance().loadModel(null, model.getAbsolutePath(), tokens.getAbsolutePath(), "English", false)
        );
    }

    @Test
    public void loadModel_reportsEspeakExtractionFailureWhenContextIsUnavailable() throws Exception {
        File model = temp.newFile("model.onnx");
        File tokens = temp.newFile("tokens.txt");
        java.nio.file.Files.write(model.toPath(), new byte[] {1, 2, 3});
        java.nio.file.Files.write(tokens.toPath(), new byte[] {1, 2, 3});

        assertEquals(
            "Error: espeak-ng-data extraction failed.",
            VoiceEngine.getInstance().loadModel(null, model.getAbsolutePath(), tokens.getAbsolutePath(), "English", false)
        );
    }

    @Test
    public void loadModel_reportsChineseHelperExtractionFailureWhenContextIsUnavailable() throws Exception {
        File model = temp.newFile("model.onnx");
        File tokens = temp.newFile("tokens.txt");
        java.nio.file.Files.write(model.toPath(), new byte[] {1, 2, 3});
        java.nio.file.Files.write(tokens.toPath(), new byte[] {1, 2, 3});

        assertEquals(
            "Error: Chinese helper data extraction failed.",
            VoiceEngine.getInstance().loadModel(null, model.getAbsolutePath(), tokens.getAbsolutePath(), "Chinese", false)
        );
    }
}
