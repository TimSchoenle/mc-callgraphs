package de.timscho.mccallgraphs.rules;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * The handlers that get exceptions no statement throws: those of the JVM itself and of native code. The solver knows
 * neither, so without this a handler could look as if it never ran. Rows: {@code M <method>}, then for each such handler
 * {@code <place> value caught-more * <exceptions>}.
 */
final class JvmExceptions {
    static final String NAME = "jvm-exceptions";

    private JvmExceptions() {}

    static RuleAnswer answer(final RawResult raw, final List<String> declaredRows) throws IOException {
        final NativeThrows natives = new NativeThrows(raw, declaredRows);
        final Code code = raw.code();
        final Marks marks = raw.marks();
        final List<String> rows = new ArrayList<>();
        int handlers = 0;
        for (int i = 0; i < code.size(); i++) {
            if (code.has(i, "\nH ")) {
                final Body body = code.body(i);
                final List<String> found =
                        new Handlers(body, marks.of(body.key()).nulls(), natives).marks();
                if (!found.isEmpty()) {
                    rows.add("M " + body.key());
                    rows.addAll(found);
                    handlers += found.size();
                }
            }
        }
        return new RuleAnswer(
                NAME, RuleAnswer.DONE, rows, List.of(code.size() + " methods, " + handlers + " handlers marked"));
    }
}
