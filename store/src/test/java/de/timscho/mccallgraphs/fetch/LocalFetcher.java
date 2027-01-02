package de.timscho.mccallgraphs.fetch;

import java.util.Set;

/** The fetcher for the tests' server, which has no certificate. */
public final class LocalFetcher {

    private LocalFetcher() {}

    /** A fetcher over http that follows a redirect to these hosts only. */
    public static Fetcher to(final Set<String> hosts) {
        return new Fetcher("http", hosts);
    }
}
