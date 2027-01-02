package de.timscho.mccallgraphs.solve.digest;

/**
 * One argument, or the result, of a call hub: a helper between a call and all the targets it met in one step.
 *
 * @param index its place among the relays of this file
 * @param hub the hub
 * @param position the number of the argument, or {@link #RESULT}
 * @param held the mark of the objects it holds
 */
record Relay(int index, Hub hub, int position, Mark held) {

    static final int RESULT = -1;

    boolean isResult() {
        return this.position == RESULT;
    }

    /**
     * A call.
     *
     * @param caller the number of the method around it
     * @param statement the number of its statement; of no use if the call stands in no body
     * @param added the text of a call that a plug-in added and that stands in no body, else empty
     */
    record Call(int caller, int statement, String added) {

        boolean isAdded() {
            return !this.added.isEmpty();
        }
    }

    /**
     * A hub: a call and the targets it was made for.
     *
     * @param call the call
     * @param nodes the number of the set of targets
     */
    record Hub(Call call, int nodes) {}
}
