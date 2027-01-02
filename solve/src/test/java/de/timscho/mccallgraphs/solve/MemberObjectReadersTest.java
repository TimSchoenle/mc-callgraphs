package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Guard of the places in the module's main code that may read the member a reflection member object stands for from
 * the object itself. With Tai-e's lazy members (option {@code reflection-members-lazy}) a member object may be a
 * placeholder whose allocation is no member, and such a read answers "no member" for it, so a model built on it would
 * silently lose the placeholder's members. The guard is a line scan, so it flags every line with a form such a read
 * takes, whatever the expression it applies to: a use of Tai-e's {@code CSObjs.toMethod}, {@code toField},
 * {@code toConstructor} or {@code toMember} (called or as a method reference) and every static import from
 * {@code CSObjs} (after which those calls carry no class name); and any type test, switch case pattern, cast or class
 * literal of {@code JMethod}, {@code JField} or {@code ClassMember}. Every flagged line is listed here with the reason it
 * is sound; a new one fails until it is reviewed and listed (it must expand placeholders through {@code LazyMembers}
 * or {@code MemberObjs}, or never see a member object). Not seen: a read split over lines so that no line holds one of
 * these forms (a type name on its own line), and a read in a library the module calls.
 */
class MemberObjectReadersTest {

    private static final Path SOURCES = Path.of("src/main/java");

    private static final String MEMBER_TYPE = "(JMethod|JField|ClassMember)";

    private static final Pattern READ =
            Pattern.compile("\\bCSObjs\\s*(\\.|::)\\s*(to(Method|Field|Constructor|Member)\\b|\\*)"
                    + "|\\binstanceof\\s+(final\\s+)?" + MEMBER_TYPE + "\\b"
                    + "|\\bcase\\s+(final\\s+)?" + MEMBER_TYPE + "\\b"
                    + "|\\(\\s*" + MEMBER_TYPE + "\\s*\\)"
                    + "|\\b" + MEMBER_TYPE + "\\s*\\.\\s*class\\b");

    /** The reviewed lines, as {@code <file name>: <trimmed line>}, each with its reason. */
    private static final Map<String, String> REVIEWED = Map.ofEntries(
            Map.entry(
                    "ContextText.java: if (allocation instanceof JMethod method) {",
                    "the text of an allocation; a placeholder's allocation gets its own text before (mockAllocation)"),
            Map.entry(
                    "MetaSiteCensus.java: } else if (meta.getAllocation() instanceof ClassMember member) {",
                    "measurement; the branch before it counts a placeholder's members"),
            Map.entry(
                    "VarHandlePlugin.java: if (object.getAllocation() instanceof JMethod member) {",
                    "reflectedMembers: a concrete member object; the branch after it expands a placeholder"),
            Map.entry(
                    "VarHandlePlugin.java: if (member instanceof JMethod method) {",
                    "reflectedMembers: selects the methods among a placeholder's members (LazyMembers.members)"),
            Map.entry(
                    "FinalFieldWrites.java: if (member instanceof JField field) {",
                    "fieldObjects: inside the MemberObjs.forEachMember callback, which hands a concrete member, or"
                            + " each member of a placeholder, later ones included; selects the fields among them"),
            Map.entry(
                    "ContextGrowthPlugin.java: private final Table methods = new Table(\"method\", METHOD_ROWS,"
                            + " MANY_KEYS, key -> CallGraphDump.key((JMethod) key));",
                    "measurement table keyed by the reached methods, never by a member object's allocation"),
            Map.entry(
                    "ContextGrowthPlugin.java: private final Table callers = new Table(\"caller\", ROWS, MANY_KEYS,"
                            + " key -> CallGraphDump.key((JMethod) key));",
                    "measurement table keyed by the calling methods, never by a member object's allocation"),
            Map.entry(
                    "PointerCensusPlugin.java: private final Table methods = new Table(\"method\","
                            + " key -> CallGraphDump.key((JMethod) key));",
                    "measurement table keyed by the methods of the variables, never by a member object's allocation"),
            Map.entry(
                    "PointerCensusPlugin.java: private final Table fields = new Table(\"field\","
                            + " key -> fieldText((JField) key));",
                    "measurement table keyed by the instance fields of field pointers, never by an allocation"),
            Map.entry(
                    "PointerCensusPlugin.java: \"array-site\", key -> key instanceof JMethod method ?"
                            + " CallGraphDump.key(method) : String.valueOf(key));",
                    "measurement table keyed by the method allocating an array, never by a member object's"
                            + " allocation"),
            Map.entry(
                    "PointerCensusPlugin.java: private final Table statics = new Table(\"static-field\","
                            + " key -> fieldText((JField) key));",
                    "measurement table keyed by the static fields of static field pointers, never by an allocation"),
            Map.entry(
                    "SolveTables.java: final String text = key instanceof String || key instanceof JMethod",
                    "measurement table keyed by the methods worked for, never by a member object's allocation"));

    @Test
    void everyReadOfAMemberFromItsObjectIsReviewed() throws IOException {
        final Map<String, Integer> found = new TreeMap<>();
        assertThat(SOURCES)
                .as("the module's main sources, from the module directory")
                .isDirectory();
        try (Stream<Path> files = Files.walk(SOURCES)) {
            for (final Path file :
                    files.filter(path -> path.toString().endsWith(".java")).toList()) {
                final List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                for (final String line : lines) {
                    if (READ.matcher(line).find()) {
                        found.merge(file.getFileName() + ": " + line.trim(), 1, Integer::sum);
                    }
                }
            }
        }
        assertThat(found)
                .as("each read of a member from its object occurs once and is reviewed in REVIEWED")
                .containsOnlyKeys(REVIEWED.keySet())
                .allSatisfy((line, count) -> assertThat(count).as(line).isEqualTo(1));
    }
}
