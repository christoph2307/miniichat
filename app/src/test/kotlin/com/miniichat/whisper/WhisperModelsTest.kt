package com.miniichat.whisper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WhisperModelsTest {
    @Test fun everyQ5ModelHasAFasterVersion() {
        WhisperModels.catalog.filter { "-q5_" in it.id }.forEach { assertNotNull(it.id, WhisperModels.fasterVersion(it.fileName)) }
        assertEquals("large-v3-turbo-german-q8_0", WhisperModels.fasterVersion("ggml-large-v3-turbo-german-q5_0.bin")?.id)
        for (f in listOf("ggml-small-q8_0.bin", "ggml-small.bin", "my-model-q5_0.bin", "")) assertNull(WhisperModels.fasterVersion(f))
    }

    @Test fun idsAreUnique() = assertEquals(WhisperModels.catalog.size, WhisperModels.catalog.map { it.id }.toSet().size)
}
