package de.timscho.mccallgraphs.rules;

import java.util.regex.Pattern;

/** The methods of libraries that matter to a collection, told by their names. {@code a/b/C#m}, without a descriptor. */
enum Library {
    /** A class of a library that holds elements. */
    CONTAINER(
            "^(java/util/(?!stream|function|regex|concurrent/(Completable|Executor|Future))|com/google/common/collect/"
                    + "|it/unimi/dsi/fastutil/|java/lang/Iterable$)"),
    /** A class whose code puts nothing of its own into a collection it is given. */
    OTHER("^(java|javax|jdk|sun|com/sun|com/google/(?!gson)|it/unimi|org/slf4j|org/apache)/"),
    /** Gson, which is asked for the type it reads. */
    GSON("^com/google/gson/"),
    PUTS("#(add|addFirst|addLast|set|put|putIfAbsent|replace|offer|offerFirst|offerLast|push|putFirst|putLast)$"),
    PUTS_ALL("#(addAll|putAll)$"),
    PUTS_BY_FUNCTION("#(computeIfAbsent|compute|computeIfPresent|merge|replaceAll)$"),
    /** Called on the collection, it gives a view through which something can be put. */
    VIEW(
            "#(subList|reversed|listIterator|entrySet|sequencedEntrySet|descending\\w*|headMap|tailMap|subMap|headSet|tailSet"
                    + "|subSet)$"),
    /** Gives the same collection, or a view or a copy of it with the same elements. */
    SAME("^(java/util/Collections#(unmodifiable|synchronized)\\w+|java/util/Objects#requireNonNull\\w*"
            + "|com/google/common/collect/Lists#reverse"
            + "|(java/util/(List|Set|Map)|com/google/common/collect/Immutable\\w+)#copyOf"
            + "|com/google/common/collect/(Lists|Sets|Maps)#new\\w+)$"),
    /** Only reads the collection it is given. */
    READS(
            "(#(addAll|putAll|containsAll|removeAll|retainAll|equals|copyOf|valueOf|println|print|append|hash|toJson|isEmpty"
                    + "|newArrayList|newHashSet|newHashMap|sort)|java/util/[\\w/]+#<init>|com/google/common/collect/\\w+#\\w+"
                    + "|java/lang/String\\w*#\\w+|org/slf4j/Logger#\\w+)$"),
    EMPTY("(java/util/Collections#empty\\w+|com/google/common/collect/(Lists|Sets|Maps)#new\\w+"
            + "|it/unimi/dsi/fastutil/[\\w/]+#emptyL?\\w*)$"),
    OF("(java/util/(List|Set|Map)|com/google/common/collect/Immutable\\w+|java/util/Collections|java/util/EnumSet)"
            + "#(of|singleton\\w*)$"),
    /** Gives a stream with no other elements. */
    SAME_STREAM(
            "^java/util/stream/Stream#(filter|sorted|distinct|limit|skip|peek|takeWhile|dropWhile|sequential|parallel"
                    + "|unordered|onClose)$"),
    STREAM_OF("(Collection|List|Set|ArrayList)#stream$"),
    COLLECTOR("Collectors#to(Unmodifiable)?(List|Set)$"),
    /** Gives what a function gives. */
    SUPPLIES("^java/util/function/\\w+#(apply|get)$"),
    /** Hands its arguments to a function. */
    CALLS_FUNCTION("^java/util/function/\\w+#(apply|accept|test)$"),
    WRITES_ENTRY("(Entry#setValue|ListIterator#(set|add))$"),
    /** Asked of a thing that holds the collection, it changes nothing in it. */
    ASKS_HOLDER(
            "^(java/util/stream/Stream|java/util/(List|Set|Collection|ArrayList|Iterator)|java/lang/(Object|Iterable))#");

    private final Pattern pattern;

    Library(final String pattern) {
        this.pattern = Pattern.compile(pattern);
    }

    boolean has(final String name) {
        return this.pattern.matcher(name).find();
    }

    /** Whether the class or method is of a library whose code is not followed. */
    static boolean isForeign(final String name) {
        return OTHER.has(name) || GSON.has(name);
    }
}
