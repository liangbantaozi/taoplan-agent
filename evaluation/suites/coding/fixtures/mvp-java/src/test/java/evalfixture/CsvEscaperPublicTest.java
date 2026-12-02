package evalfixture;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CsvEscaperPublicTest {
    @Test void leavesPlainFieldAlone() { assertEquals("plain", CsvEscaper.escape("plain")); }
}
