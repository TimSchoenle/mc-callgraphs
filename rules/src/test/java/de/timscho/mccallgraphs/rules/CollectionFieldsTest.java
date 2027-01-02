package de.timscho.mccallgraphs.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassSignature;
import java.lang.classfile.attribute.SignatureAttribute;
import java.lang.constant.ClassDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A book with a list of names, and every way to the list this question follows. As it stands only texts come into it.
 * Each test changes one row, and that has to be seen.
 */
class CollectionFieldsTest {
    private static final String NAMES = "a/Book#names:Ljava/util/List;";
    private static final String SETS = "a/Sets#sets(Ljava/lang/reflect/Field;Ljava/lang/Object;Ljava/lang/Object;)V";
    private static final String STATIC = "s- this=-1 params=[] returns=[] numbers=[]";
    private static final String FACTORY = "dynamic java/lang/invoke/LambdaMetafactory#metafactory(X)Y apply "
            + "()Ljava/util/function/Function; type:X handle:REF_invokeStatic:";

    private static final int BOOK = 0;
    private static final int LIST = 1;
    private static final int TEXT = 2;
    private static final int ARRAY = 3;

    @TempDir
    private Path folder;

    private PlantedResult planted;

    @BeforeEach
    void plant() {
        this.planted = new PlantedResult(this.folder.resolve("raw"))
                .type("java/util/Collection", "interface", "java/lang/Object")
                .type("java/util/List", "interface", "java/lang/Object", "java/util/Collection")
                .type("java/util/ArrayList", "class", "java/lang/Object", "java/util/List")
                .type("java/lang/String", "class", "java/lang/Object")
                .type("java/lang/Integer", "class", "java/lang/Object")
                .type("a/Book", "class", "java/lang/Object")
                .type("a/Pair", "class", "java/lang/Object")
                .type("com/google/gson/reflect/TypeToken", "class", "java/lang/Object")
                .type("a/Texts", "class", "com/google/gson/reflect/TypeToken")
                .type("a/Numbers", "class", "com/google/gson/reflect/TypeToken")
                .rows("fields", NAMES + " -", "java/util/ArrayList#elementData:[Ljava/lang/Object; -")
                .rows("fields", "a/Pair#value:Ljava/lang/Object; -")
                .rows("objects", "a.Book\tnew\t0", "java.util.ArrayList\tnew\t0", "java.lang.String\tconstant\t0")
                .rows("objects", "java.lang.Object[]\tnew\t0")
                .heap(1, LIST, ARRAY)
                .holds(SETS, 1, TEXT);
        this.plantMakers();
        this.plantUsers();
    }

    private void plantMakers() {
        this.planted
                .method(
                        "a/Book#<init>()V",
                        "i- this=0 params=[] returns=[] numbers=[]",
                        "N 1@0 1 1 java.util.ArrayList",
                        "I 2@4 1 -1 1 [] java.util.ArrayList#<init> ()V special",
                        "S 3@5 1 0 0 1")
                .method(
                        "a/Book#add(I)V",
                        "i- this=0 params=[1] returns=[] numbers=[1I]",
                        "I 1@1 2 2 -1 [1] java.lang.String#valueOf (I)Ljava/lang/String; static",
                        "L 2@2 2 0 0 3",
                        "I 3@3 2 -1 3 [2] java.util.List#add (Ljava/lang/Object;)Z interface")
                .method(
                        "a/Book#read(Lcom/google/gson/Gson;Ljava/lang/String;)V",
                        "i- this=0 params=[1,2] returns=[] numbers=[]",
                        "N 1@1 3 3 a.Texts",
                        "I 2@2 3 4 3 [] com.google.gson.reflect.TypeToken#getType ()Ljava/lang/reflect/Type; dispatch",
                        "I 3@3 3 5 1 [2,4] com.google.gson.Gson#fromJson "
                                + "(Ljava/lang/String;Ljava/lang/reflect/Type;)Ljava/lang/Object; dispatch",
                        "K 4@4 3 6 5 java.util.List",
                        "S 5@5 3 0 0 6")
                .method(
                        "a/Book#copy()V",
                        "i- this=0 params=[] returns=[] numbers=[]",
                        "L 1@1 4 0 0 1",
                        "I 2@2 4 2 1 [] java.util.List#stream ()Ljava/util/stream/Stream; interface",
                        "I 3@3 4 3 -1 [] " + FACTORY + "a/Use#name(Ljava/lang/String;)Ljava/lang/String;",
                        "I 4@4 4 4 2 [3] java.util.stream.Stream#map "
                                + "(Ljava/util/function/Function;)Ljava/util/stream/Stream; interface",
                        "I 5@5 4 5 4 [] java.util.stream.Stream#toList ()Ljava/util/List; interface",
                        "S 6@6 4 0 0 5")
                .method(
                        "a/Use#name(Ljava/lang/String;)Ljava/lang/String;",
                        "s- this=-1 params=[0] returns=[0] numbers=[]",
                        "R 1@1 9 0");
    }

    private void plantUsers() {
        this.planted
                .method(
                        "a/Book#put(Ljava/lang/Object;)V",
                        "i- this=0 params=[1] returns=[] numbers=[]",
                        "L 1@1 5 0 0 2",
                        "I 2@2 5 -1 2 [1] java.util.List#add (Ljava/lang/Object;)Z interface")
                .method(
                        "a/Book#pass(Ljava/lang/Object;)V",
                        "i- this=0 params=[1] returns=[] numbers=[]",
                        "I 1@1 6 -1 0 [1] a.Book#put (Ljava/lang/Object;)V dispatch")
                .method(
                        "a/Use#puts(La/Book;)V",
                        "s- this=-1 params=[0] returns=[] numbers=[]",
                        "V 1@1 7 1 \"one\"",
                        "I 2@2 7 -1 0 [1] a.Book#pass (Ljava/lang/Object;)V dispatch")
                .method(
                        "a/Use#screen(La/Book;)V",
                        "s- this=-1 params=[0] returns=[] numbers=[]",
                        "L 1@1 8 0 0 1",
                        "V 2@2 8 2 \"two\"",
                        "I 3@3 8 -1 1 [2] java.util.List#add (Ljava/lang/Object;)Z interface")
                .method(
                        "a/Use#holds(La/Book;)V",
                        "s- this=-1 params=[0] returns=[] numbers=[]",
                        "L 1@1 9 0 0 1",
                        "N 2@2 9 2 a.Pair",
                        "I 3@3 9 -1 2 [1] a.Pair#<init> (Ljava/lang/Object;)V special",
                        "L 4@4 9 2 2 3",
                        "K 5@5 9 4 3 java.lang.String")
                .method(
                        "a/Pair#<init>(Ljava/lang/Object;)V",
                        "i- this=0 params=[1] returns=[] numbers=[]",
                        "S 1@1 9 2 0 1")
                .method(
                        SETS,
                        "s- this=-1 params=[0,1,2] returns=[] numbers=[]",
                        "I 1@1 9 -1 0 [1,2] java.lang.reflect.Field#set (Ljava/lang/Object;Ljava/lang/Object;)V dispatch");
    }

    private static byte[] token(final String name, final String element) {
        return ClassFile.of()
                .build(
                        ClassDesc.ofInternalName(name),
                        type -> type.with(SignatureAttribute.of(ClassSignature.parseFrom(
                                "Lcom/google/gson/reflect/TypeToken<Ljava/util/List<L" + element + ";>;>;"))));
    }

    private CollectionFields.Answer ask() throws IOException {
        final Path jar = this.folder.resolve("program.jar");
        try (OutputStream file = Files.newOutputStream(jar);
                ZipOutputStream out = new ZipOutputStream(file)) {
            for (final Map.Entry<String, String> one : Map.of(
                            "a/Texts", "java/lang/String", "a/Numbers", "java/lang/Integer")
                    .entrySet()) {
                out.putNextEntry(new ZipEntry(one.getKey() + ".class"));
                out.write(token(one.getKey(), one.getValue()));
            }
        }
        final RawResult raw = this.planted.write();
        final ProgramFiles files = new ProgramFiles(jar, List.of(), Path.of(System.getProperty("java.home")));
        return CollectionFields.ask(
                raw, ClassFiles.of(files, raw.classes()), Map.of(NAMES, Set.of("java/lang/String")));
    }

    private static List<String> open(final CollectionFields.Answer answer) {
        return answer.notes().stream()
                .filter(note -> note.startsWith("        OPEN "))
                .map(note -> note.substring("        OPEN ".length()))
                .toList();
    }

    @Test
    void aFieldThatGetsOnlyWhatItDeclaresIsSettled() throws IOException {
        final CollectionFields.Answer answer = this.ask();

        assertThat(open(answer)).isEmpty();
        assertThat(answer.settled()).isEqualTo(Map.of(NAMES, true));
        assertThat(answer.limits()).hasSize(2).anyMatch(one -> one.startsWith("native code is not asked"));
        assertThat(answer.notes())
                .contains("          a/Book#read[1@1] Gson reads Ljava/util/List<Ljava/lang/String;>;")
                .contains("          a/Book#copy[3@3] maps to java/lang/String")
                .contains("          a/Use#puts[1@1] gives java/lang/String");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "java.lang.String#valueOf (I)Ljava/lang/String; | java.lang.Integer#valueOf (I)Ljava/lang/Integer;",
                "K 5@5 9 4 3 java.lang.String | K 5@5 9 4 3 java.util.List",
                "'V 1@1 7 1 \"one\"' | N 1@1 7 1 java.lang.Integer",
                "handle:REF_invokeStatic:a/Use#name(Ljava/lang/String;)Ljava/lang/String; | handle:REF_invokeStatic:a/Use#size(Ljava/lang/String;)Ljava/lang/Integer;",
                "'V 2@2 8 2 \"two\"' | N 2@2 8 2 java.lang.Integer",
                "N 1@1 3 3 a.Texts | N 1@1 3 3 a.Numbers",
                "N 1@1 3 3 a.Texts | N 1@1 3 3 java.lang.Object",
                "N 1@0 1 1 java.util.ArrayList | N 1@0 1 1 a.OwnList",
                "I 5@5 4 5 4 [] java.util.stream.Stream#toList | I 5@5 4 5 4 [] java.util.stream.IntStream#toList",
                "I 3@3 8 -1 1 [2] java.util.List#add | I 3@3 8 -1 1 [2] java.util.List#computeIfAbsent",
                "I 3@3 8 -1 1 [2] java.util.List#add | I 3@3 8 -1 2 [1] java.util.concurrent.Executor#execute",
                "I 2@2 7 -1 0 [1] a.Book#pass | I 2@2 7 -1 0 [1] a.Book#nobody"
            })
    void eachChangedRowOpensTheField(final String old, final String changed) throws IOException {
        this.planted.change(old, changed);

        final CollectionFields.Answer answer = this.ask();

        assertThat(answer.settled()).isEqualTo(Map.of(NAMES, false));
        assertThat(open(answer)).isNotEmpty();
    }

    @Test
    void aWriteByReflectionIntoTheOwnerOpensTheField() throws IOException {
        this.planted.holds(SETS, 1, BOOK);
        assertThat(open(this.ask())).containsExactly("may be written by a/Sets#sets[1@1]");
    }

    @Test
    void aStreamOfObjectsWritesOnlyWhatIsSerializable() throws IOException {
        final String stream = "java/io/ObjectStreamClass$FieldReflector#setObjFieldValues(Ljava/lang/Object;)V";
        this.planted
                .method(
                        stream,
                        "i- this=0 params=[1] returns=[] numbers=[]",
                        "I 1@1 9 -1 2 [1,3] jdk.internal.misc.Unsafe#putReference (X)V dispatch")
                .holds(stream, 1, BOOK);
        assertThat(this.ask().settled()).isEqualTo(Map.of(NAMES, true));

        this.planted.type("a/Shelf", "class", "a/Book", "java/io/Serializable");
        this.planted.rows("objects", "a.Shelf\tnew\t0").holds(stream, 1, ARRAY + 1);
        assertThat(open(this.ask())).hasSize(1).first().asString().contains("setObjFieldValues[1@1]");
    }

    @Test
    void aWriteIntoTheArrayOfAListIsNamedAsALimit() throws IOException {
        this.planted
                .method(
                        "a/Raw#fills()V",
                        STATIC,
                        "I 1@1 9 -1 2 [1,3,4] jdk.internal.misc.Unsafe#putReference (X)V dispatch")
                .holds("a/Raw#fills()V", 1, ARRAY);
        assertThat(this.ask().limits()).hasSize(3).first().asString().endsWith("not ruled out: a/Raw#fills[1@1]");
    }

    @Test
    void aHandleOfTheFieldOpensIt() throws IOException {
        this.planted.rows("decided", "handle-field\ta/H#writes()V[1@1]\t<a.Book: java.util.List names>");
        assertThat(open(this.ask())).containsExactly("may be written by a/H#writes");
    }

    @Test
    void aPutByReflectionOpensEveryField() throws IOException {
        this.planted.call(SETS, 1, "ReflectiveCallEdge", "java/util/ArrayList#add(Ljava/lang/Object;)Z");
        assertThat(open(this.ask()))
                .containsExactly("may be written by a/Sets#sets by reflection: java/util/ArrayList#add");
    }

    @Test
    void aFlowIntoTheFieldOpensItUnlessGsonReadsIt() throws IOException {
        final String gson = "com/google/gson/internal/bind/ReflectiveTypeAdapterFactory$2#readIntoField(X)V";
        this.planted.method(gson, STATIC);
        this.planted.rows("flows", "flow REFLECTION - OTHER v:12:0:0 f:0:1 -");
        final CollectionFields.Answer answer = this.ask();
        assertThat(answer.settled()).isEqualTo(Map.of(NAMES, true));
        assertThat(answer.notes()).anyMatch(note -> note.endsWith("and Gson reads it as declared"));

        this.planted.rows("flows", "flow REFLECTION - OTHER v:1:0:0 f:0:1 -");
        assertThat(open(this.ask())).containsExactly("written by a/Book#add");
    }

    @Test
    void aProgramWithoutAnyWriteByReflectionIsRefused() {
        this.planted.change("java.lang.reflect.Field#set", "java.lang.reflect.Field#get");
        assertThatThrownBy(this::ask).isInstanceOf(IOException.class).hasMessageContaining("cannot be");
    }
}
