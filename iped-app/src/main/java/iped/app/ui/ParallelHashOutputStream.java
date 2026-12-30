package iped.app.ui;

import java.io.IOException;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Output stream that computes hashes of the data written to it. Each block is
 * hashed by other threads while it is written to the underlying stream, so the
 * hashes do not make the writing slower.
 *
 * It must receive large blocks, as each one is handed to the other threads: wrap
 * it in a buffered stream.
 */
public class ParallelHashOutputStream extends OutputStream {

    private final OutputStream out;
    private final MessageDigest[] digests;
    private final Future<?>[] pending;
    private final ExecutorService executor;
    private String[] hashes;

    /**
     * @param algorithms
     *            names of the hashes, like "MD5" and "SHA-256"
     */
    public ParallelHashOutputStream(OutputStream out, String... algorithms) {
        this.out = out;
        digests = new MessageDigest[algorithms.length];
        try {
            for (int i = 0; i < algorithms.length; i++) {
                digests[i] = MessageDigest.getInstance(algorithms[i]);
            }
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalArgumentException(e);
        }
        pending = new Future<?>[digests.length];
        executor = Executors.newFixedThreadPool(digests.length, r -> {
            Thread thread = new Thread(r, "export-hash");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    public void write(int b) throws IOException {
        write(new byte[] { (byte) b }, 0, 1);
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
        for (int i = 0; i < digests.length; i++) {
            MessageDigest digest = digests[i];
            pending[i] = executor.submit(() -> digest.update(b, off, len));
        }
        try {
            out.write(b, off, len);
        } finally {
            // the block can be changed by the caller only after it was hashed
            waitHashes();
        }
    }

    private void waitHashes() {
        boolean interrupted = false;
        for (Future<?> future : pending) {
            while (true) {
                try {
                    future.get();
                    break;
                } catch (InterruptedException e) {
                    interrupted = true;
                } catch (ExecutionException e) {
                    throw new IllegalStateException(e.getCause());
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void flush() throws IOException {
        out.flush();
    }

    @Override
    public void close() throws IOException {
        try {
            out.close();
        } finally {
            executor.shutdown();
        }
    }

    /**
     * Must be called after all the data was written.
     *
     * @param index
     *            position of the algorithm in the constructor
     * @return the hash in upper case hexadecimal
     */
    public String getHash(int index) {
        if (hashes == null) {
            hashes = new String[digests.length];
            for (int i = 0; i < digests.length; i++) {
                hashes[i] = HexFormat.of().withUpperCase().formatHex(digests[i].digest());
            }
        }
        return hashes[index];
    }

}
