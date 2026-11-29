package app.trata.core.bench

import app.trata.core.extract.Extractor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class BenchTest {
    @Test
    fun `reference sentences extract their expected fields from native script`() {
        for (s in BenchSentences.ALL) {
            assertEquals(4, Metrics.fieldsCorrect(s, Extractor(s.lang).extract(s.native)), s.id)
        }
    }

    @Test
    fun `reference sentences extract their expected fields from the romanised prompt`() {
        for (s in BenchSentences.ALL) {
            assertEquals(4, Metrics.fieldsCorrect(s, Extractor(s.lang).extract(s.romanised)), s.id)
        }
    }

    @Test
    fun `word accuracy`() {
        assertEquals(1.0, Metrics.wordAccuracy("हम तीन लोग हैं", "हम तीन लोग हैं।"))
        assertEquals(0.75, Metrics.wordAccuracy("हम तीन लोग हैं", "हम तीन लोग है"))
        assertEquals(0.5, Metrics.wordAccuracy("a b c d", "a c"))
        assertEquals(1.0, Metrics.wordAccuracy("मंज़िल", "मंजिल"))
    }
}
