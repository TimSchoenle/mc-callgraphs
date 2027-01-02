package de.timscho.mccallgraphs.rules;

import java.nio.file.Path;

/** A small program that writes one object of {@link de.timscho.mccallgraphs.rules.sample.Values} with Gson. */
final class GsonWorld {
    static final String SAMPLE = "de/timscho/mccallgraphs/rules/sample/";
    static final String MAIN = "a/Main#main()V";
    static final String KEPT = SAMPLE + "Values$Kept#size()I";
    static final String OTHER = SAMPLE + "Values$Other#size()J";
    static final String BOXES_INT = "java/lang/Integer#valueOf(I)Ljava/lang/Integer;";
    static final String BOXES_LONG = "java/lang/Long#valueOf(J)Ljava/lang/Long;";
    static final String ONLY = "a/Only#used()V";

    private static final String TO_JSON = "com/google/gson/Gson#toJson(Ljava/lang/Object;)Ljava/lang/String;";
    private static final String SETS = "a/Sets#sets(Ljava/lang/reflect/Field;Ljava/lang/Object;Ljava/lang/Object;)V";
    private static final int ARRAY = 2;
    private static final int TEXT = 3;
    private static final int OF_OTHER = 4;

    private GsonWorld() {}

    /** The classes of the program that have a class file. */
    static String[] classes() {
        return new String[] {SAMPLE + "Values", SAMPLE + "Values$Kept", SAMPLE + "Values$Other"};
    }

    /**
     * The result of the program.
     *
     * @param holdsOther whether the sets of the solve say that the list of texts can hold the other record
     */
    static PlantedResult plant(final Path folder, final boolean holdsOther) {
        final String values = SAMPLE + "Values";
        final PlantedResult planted = new PlantedResult(folder)
                .type("java/util/Collection", "interface", "java/lang/Object")
                .type("java/util/List", "interface", "java/lang/Object", "java/util/Collection")
                .type("java/util/ArrayList", "class", "java/lang/Object", "java/util/List")
                .type("java/lang/String", "class", "java/lang/Object")
                .type(values, "class", "java/lang/Object")
                .type(values + "$Kept", "class", "java/lang/Record")
                .type(values + "$Other", "class", "java/lang/Record")
                .rows("fields", values + "#names:Ljava/util/List; -")
                .rows("fields", "java/util/ArrayList#elementData:[Ljava/lang/Object; -")
                .rows("objects", (values + "\tnew\t0").replace('/', '.'))
                .rows("objects", "java.util.ArrayList\tnew\t0", "java.lang.Object[]\tnew\t0")
                .rows("objects", "java.lang.String\tconstant\t0")
                .rows("objects", (values + "$Other\tnew\t0").replace('/', '.'))
                .rows("starts", MAIN + "\t0")
                .heap(0, 0, 1)
                .heap(1, 1, ARRAY)
                .holds(SETS, 1, TEXT);
        if (holdsOther) {
            planted.heap(-1, ARRAY, TEXT, OF_OTHER);
        } else {
            planted.heap(-1, ARRAY, TEXT);
        }
        plantCode(planted);
        return planted.call(MAIN, 2, "virtual", TO_JSON)
                .call(TO_JSON, 1, "virtual", GsonCalls.WRITE)
                .call(GsonCalls.WRITE, 5, "ReflectiveCallEdge", KEPT, OTHER, BOXES_INT, BOXES_LONG)
                .call(OTHER, 1, "static", ONLY);
    }

    private static void plantCode(final PlantedResult planted) {
        final String empty = "s- this=-1 params=[] returns=[] numbers=[]";
        planted.method(
                        MAIN,
                        empty,
                        "N 0@0 1 1 " + SAMPLE.replace('/', '.') + "Values",
                        "N 1@1 1 2 com.google.gson.Gson",
                        "I 2@2 1 3 2 [1] com.google.gson.Gson#toJson (Ljava/lang/Object;)Ljava/lang/String; dispatch")
                .method(
                        TO_JSON,
                        "i- this=0 params=[1] returns=[] numbers=[]",
                        "I 1@1 1 -1 2 [3,1] com.google.gson.TypeAdapter#write (X)V dispatch")
                .method(
                        GsonCalls.WRITE,
                        "i- this=0 params=[1,2] returns=[] numbers=[]",
                        "I 5@20 1 4 3 [2,5] java.lang.reflect.Method#invoke (X)Ljava/lang/Object; dispatch")
                .method(
                        SAMPLE + "Values#<init>()V",
                        "i- this=0 params=[] returns=[] numbers=[]",
                        "N 1@1 1 1 java.util.ArrayList",
                        "S 2@2 1 0 0 1",
                        "V 3@3 1 2 \"text\"",
                        "I 4@4 1 -1 1 [2] java.util.List#add (Ljava/lang/Object;)Z interface")
                .method(
                        SETS,
                        "s- this=-1 params=[0,1,2] returns=[] numbers=[]",
                        "I 1@1 9 -1 0 [1,2] java.lang.reflect.Field#set (Ljava/lang/Object;Ljava/lang/Object;)V dispatch")
                .method(KEPT, empty)
                .method(OTHER, empty, "I 1@1 1 -1 -1 [] a.Only#used ()V static")
                .method(BOXES_INT, empty)
                .method(BOXES_LONG, empty)
                .method(ONLY, empty);
    }
}
