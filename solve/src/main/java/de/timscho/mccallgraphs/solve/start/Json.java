package de.timscho.mccallgraphs.solve.start;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * A value in a JSON text. It is the only class that knows the library that reads JSON.
 *
 * <p>A value that is not there is empty: it has no text, no number, no fields and no elements.
 */
final class Json {

    private final JsonNode node;

    private Json(final JsonNode node) {
        this.node = node;
    }

    /**
     * Reads a text.
     *
     * @param content the text in UTF-8
     * @param what what it is, for the fault
     * @throws RefusedException if it is no JSON
     */
    static Json read(final byte[] content, final String what) throws RefusedException {
        try {
            return new Json(new ObjectMapper().readTree(new String(content, StandardCharsets.UTF_8)));
        } catch (final JsonProcessingException e) {
            throw new RefusedException(Fault.Kind.GAME_FILE, what + " cannot be read: " + e.getOriginalMessage());
        }
    }

    /** The value behind these names, each a field of the one before. */
    Json at(final String... names) {
        JsonNode found = this.node;
        for (final String name : names) {
            found = found.path(name);
        }
        return new Json(found);
    }

    boolean exists() {
        return !this.node.isMissingNode();
    }

    /** The elements of a list. */
    List<Json> elements() {
        final List<Json> elements = new ArrayList<>();
        if (this.node.isArray()) {
            this.node.forEach(one -> elements.add(new Json(one)));
        }
        return List.copyOf(elements);
    }

    /** The names of the fields of an object. */
    List<String> names() {
        final List<String> names = new ArrayList<>();
        this.node.fieldNames().forEachRemaining(names::add);
        return List.copyOf(names);
    }

    String text() {
        return this.node.asText();
    }

    boolean isWholeNumber() {
        return this.node.isIntegralNumber();
    }

    long number() {
        return this.node.asLong();
    }
}
