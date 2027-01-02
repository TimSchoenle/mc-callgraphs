package de.timscho.mccallgraphs.fetch;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;

/**
 * Gets files over https and gives them their name only when size and checksums are right.
 *
 * <p>A file that is there and right needs no network. Any number of processes may ask for the same file at once: each
 * writes a file of its own beside the target and moves it into place in one step.
 *
 * <p>A redirect is refused unless it leads, over https, to a host the caller named.
 */
public final class Fetcher {

    private static final Duration CONNECT = Duration.ofSeconds(30);
    private static final Duration ANSWER = Duration.ofSeconds(60);
    private static final int REDIRECTS = 5;
    private static final int OK = 200;
    private static final Set<Integer> REDIRECT = Set.of(301, 302, 303, 307, 308);

    private final String scheme;
    private final Set<String> redirectHosts;

    /**
     * A fetcher.
     *
     * @param redirectHosts the hosts a redirect may lead to; empty refuses every redirect
     */
    public Fetcher(final Set<String> redirectHosts) {
        this("https", redirectHosts);
    }

    /** A fetcher of another scheme, as the tests' server has no certificate. */
    Fetcher(final String scheme, final Set<String> redirectHosts) {
        this.scheme = scheme;
        this.redirectHosts = Set.copyOf(redirectHosts);
    }

    /**
     * Makes sure that a file is there and right.
     *
     * @param wanted the file as its list names it
     * @param target where it belongs; a wrong file there is replaced
     * @return whether it came over the network
     * @throws FetchException if the file is not right or cannot be had
     * @throws IOException if the disk fails
     * @throws InterruptedException if the thread is interrupted while it waits for the network
     */
    public boolean fetch(final WantedFile wanted, final Path target) throws IOException, InterruptedException {
        if (FileCheck.isRight(target, wanted)) {
            return false;
        }
        final Path folder = target.toAbsolutePath().getParent();
        if (folder == null) {
            throw new IllegalArgumentException("no file name: " + target);
        }
        Files.createDirectories(folder);
        final Path part = Files.createTempFile(folder, "fetch-", ".part");
        try {
            this.download(wanted, target, part);
            place(wanted, part, target);
        } finally {
            Files.deleteIfExists(part);
        }
        return true;
    }

    /**
     * The content of a list that has no checksum anywhere, as it changes with every new file it names. Only the
     * connection says whom it is from, so nothing but such a list is read this way.
     *
     * @param address where it is
     * @param limit the most bytes it may have
     * @return its content
     * @throws FetchException if it cannot be had or is longer
     * @throws InterruptedException if the thread is interrupted while it waits for the network
     */
    public byte[] list(final URI address, final int limit) throws FetchException, InterruptedException {
        final String what = "the list at " + address;
        try (HttpClient client = client()) {
            try (InputStream in = this.open(client, address, what)) {
                final byte[] content = in.readNBytes(limit + 1);
                if (content.length > limit) {
                    throw new FetchException(what + " is longer than " + limit + " bytes");
                }
                return content;
            } finally {
                client.shutdownNow();
            }
        } catch (final FetchException e) {
            throw e;
        } catch (final IOException e) {
            throw new FetchException(what + " cannot be had: " + e, e);
        }
    }

    private static HttpClient client() {
        return HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(CONNECT)
                .build();
    }

    private void download(final WantedFile wanted, final Path target, final Path part)
            throws IOException, InterruptedException {
        try (HttpClient client = client()) {
            final Optional<String> fault;
            try (InputStream in = this.open(client, wanted.address(), describe(wanted, target));
                    OutputStream out = Files.newOutputStream(part)) {
                fault = FileCheck.copy(in, out, wanted);
            } finally {
                client.shutdownNow();
            }
            if (fault.isPresent()) {
                throw new FetchException(describe(wanted, target) + " " + fault.get());
            }
        } catch (final FetchException e) {
            throw e;
        } catch (final IOException e) {
            throw new FetchException(describe(wanted, target) + " is not there and cannot be had: " + e, e);
        }
    }

    /** The content at the address, after the redirects that are allowed. */
    private InputStream open(final HttpClient client, final URI first, final String what)
            throws IOException, InterruptedException {
        URI address = first;
        if (!this.hasScheme(address)) {
            throw new FetchException(what + ": not an address of " + this.scheme);
        }
        for (int step = 0; step <= REDIRECTS; step++) {
            final HttpResponse<InputStream> answer = client.send(
                    HttpRequest.newBuilder(address).timeout(ANSWER).build(), HttpResponse.BodyHandlers.ofInputStream());
            if (answer.statusCode() == OK) {
                return answer.body();
            }
            answer.body().close();
            if (!REDIRECT.contains(answer.statusCode())) {
                throw new FetchException(what + ": the server answers " + answer.statusCode());
            }
            address = this.redirected(what, address, answer);
        }
        throw new FetchException(what + " leads elsewhere more than " + REDIRECTS + " times");
    }

    private URI redirected(final String what, final URI from, final HttpResponse<InputStream> answer)
            throws FetchException {
        final String location = answer.headers().firstValue("Location").orElse("");
        final URI to;
        try {
            to = from.resolve(location);
        } catch (final IllegalArgumentException e) {
            throw new FetchException(what + " leads to no address: " + location, e);
        }
        if (!this.hasScheme(to) || !this.redirectHosts.contains(to.getHost())) {
            throw new FetchException(what + " leads to " + to + ", which is not allowed");
        }
        return to;
    }

    private boolean hasScheme(final URI address) {
        return this.scheme.equalsIgnoreCase(address.getScheme()) && address.getHost() != null;
    }

    /** Moves the checked file into place. Another process may have been faster: then its file, checked too, stays. */
    private static void place(final WantedFile wanted, final Path part, final Path target) throws IOException {
        try {
            Files.move(part, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (final AtomicMoveNotSupportedException e) {
            throw e;
        } catch (final FileSystemException e) {
            if (!FileCheck.isRight(target, wanted)) {
                throw e;
            }
        }
    }

    private static String describe(final WantedFile wanted, final Path target) {
        return target + " (from " + wanted.address() + ")";
    }
}
