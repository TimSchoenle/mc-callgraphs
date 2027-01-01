package de.timscho.mccallgraphs.packer;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class TextFormTest {

    /** Quotes, backslashes, all escapes, a blank, half of a surrogate pair, and texts that look like an escape. */
    private static final String HARD =
            "say \"no\" \\ or\nbreak | tab\t\b\f\r end \0 half " + (char) 0xd800 + " and \\u0041 \\_ \\0 \\n \\\"\\";

    @Test
    void writesEachFormByItsRule() {
        assertThat(TextForm.LITERAL.written("a\"b\\c\nd|e\b f")).isEqualTo("a\\\\\"b\\\\\\\\c\\\\nd\\|e\\\\b f");
        assertThat(TextForm.VALUE.written("a\"b\\c\nd|e\b f")).isEqualTo("a\"b\\\\c\\nd\\|e\b f");
        assertThat(TextForm.BODY.written("a\"b\\c\nd|e\0 f")).isEqualTo("a\"b\\\\c\\nd\\|e\\0\\_f");
        assertThat(TextForm.LITERAL.written("\ud800")).isEqualTo("\\ud800");
    }

    @ParameterizedTest
    @EnumSource(TextForm.class)
    void readsBackWhatItWrote(final TextForm form) {
        assertThat(form.read(form.written(HARD))).isEqualTo(HARD);
        assertThat(form.read("")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\\", "a\\x", "a\\u12", "a\\u12g4", "a\tb", "\\u0041"})
    void refusesWhatNoFormWrites(final String written) {
        assertThat(TextForm.LITERAL.read(written)).isNull();
        assertThat(TextForm.BODY.read(written)).isNull();
    }
}
