package de.timscho.mccallgraphs.solve;

import java.lang.ref.WeakReference;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.stream.Stream;
import pascal.taie.World;
import pascal.taie.language.annotation.Annotation;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JField;
import pascal.taie.language.classes.JMethod;

/**
 * The deterministic text of an annotation object of the analysis (Tai-e's {@code MetaObjHelper#getAnnotationObj}): the
 * annotation's type and the program element it is attached to (a class, a field, a method or a parameter of a method),
 * never the annotation's own text. The analysis makes one object per {@link Annotation} instance, which has no
 * equality of its own, so two occurrences of one annotation with equal element values are two objects and need two
 * texts; and the element values, which the annotation keeps in a map whose iteration order differs between runs, are
 * not written. Both frontends make one instance per occurrence; should one ever share an instance between elements, it
 * is named by the byte-smallest of their texts, so every instance has one text and two instances never share one: an
 * element holds at most one annotation of a type.
 */
final class AnnotationSites {

    /** The world {@link #indexedSites} was built from; weak, so the index never keeps a finished world alive. */
    private static WeakReference<World> indexed = new WeakReference<>(null);

    /** The element text of every annotation instance of the {@link #indexed} world. */
    private static IdentityHashMap<Annotation, String> indexedSites = new IdentityHashMap<>();

    private AnnotationSites() {}

    /**
     * Returns the text of an annotation of the current world, built from its type and the element it is attached to.
     * The first call for a world indexes the annotations of all its classes, members and parameters; an annotation the
     * index lacks makes it index again, as the hierarchy may have loaded classes since (a call during the solve).
     *
     * @param annotation the annotation
     * @return its text, {@code @<type> on <element>}
     * @throws IllegalStateException if no class, field, method or parameter of the world holds the annotation
     */
    static synchronized String text(final Annotation annotation) {
        final World world = World.get();
        String site = indexed.get() == world ? indexedSites.get(annotation) : null;
        if (site == null) {
            indexedSites = index(world.getClassHierarchy().allClasses());
            indexed = new WeakReference<>(world);
            site = indexedSites.get(annotation);
        }
        if (site == null) {
            throw new IllegalStateException("the annotation @" + annotation.getType()
                    + " is attached to no class, field, method or parameter of the world");
        }
        return "@" + annotation.getType() + " on " + site;
    }

    /**
     * Indexes the annotation instances of classes, their fields, methods and method parameters by the text of the
     * element they are attached to.
     *
     * @param classes the classes
     * @return the element text of each annotation instance, by identity
     */
    static IdentityHashMap<Annotation, String> index(final Stream<JClass> classes) {
        final IdentityHashMap<Annotation, String> sites = new IdentityHashMap<>();
        classes.forEach(type -> {
            if (!type.getAnnotations().isEmpty()) {
                attach(sites, type.getAnnotations(), "class " + type.getName());
            }
            for (final JField field : type.getDeclaredFields()) {
                if (!field.getAnnotations().isEmpty()) {
                    attach(sites, field.getAnnotations(), "field " + field.getSignature());
                }
            }
            for (final JMethod method : type.getDeclaredMethods()) {
                attach(sites, method, method.getAnnotations(), "method ");
                for (int index = 0; index < method.getParamCount(); index++) {
                    attach(sites, method, method.getParamAnnotations(index), "parameter " + index + " of ");
                }
            }
        });
        return sites;
    }

    /** Attaches annotations of a method or of its parameter; the method's key is built only when one is there. */
    private static void attach(
            final IdentityHashMap<Annotation, String> sites,
            final JMethod method,
            final Collection<Annotation> annotations,
            final String prefix) {
        if (!annotations.isEmpty()) {
            attach(sites, annotations, prefix + CallGraphDump.key(method));
        }
    }

    /**
     * Records the element text of annotations; an annotation already recorded for another element keeps the
     * byte-smaller of the two texts.
     *
     * @param sites the element text of each annotation instance met so far, by identity
     * @param annotations the annotations attached to the element
     * @param site the text of the element
     */
    static void attach(
            final IdentityHashMap<Annotation, String> sites,
            final Collection<Annotation> annotations,
            final String site) {
        for (final Annotation annotation : annotations) {
            sites.merge(annotation, site, (kept, met) -> CallGraphText.BYTE_ORDER.compare(kept, met) <= 0 ? kept : met);
        }
    }
}
