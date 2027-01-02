package de.timscho.mccallgraphs.rules;

/**
 * A variable of a method.
 *
 * @param method {@code a/b/C#m(I)V}
 * @param variable its number
 */
record Place(String method, int variable) implements Comparable<Place> {

    static Place of(final String method, final String variable) {
        return new Place(method, Integer.parseInt(variable));
    }

    @Override
    public int compareTo(final Place other) {
        final int byMethod = this.method.compareTo(other.method);
        return byMethod != 0 ? byMethod : Integer.compare(this.variable, other.variable);
    }
}
