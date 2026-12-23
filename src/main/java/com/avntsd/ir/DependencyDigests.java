package com.avntsd.ir;

import com.avntsd.util.Hashing;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Content digests of dependency files, computed once per process.
 *
 * <p>Every translation unit lists the same system and project headers; hashing them again for each unit is
 * pure redundancy. Entries are keyed by path, size, modification time and file identity, so a file changed
 * during the run is re-hashed. Misses are hashed together so the native multi-buffer kernels can be used.
 */
final class DependencyDigests {
    private record Key(Path path, long size, long modifiedNanos, Object fileKey) {}
    private static final long WHOLE_FILE_LIMIT = 8L << 20;
    private static final Map<Key, String> MEMO = new ConcurrentHashMap<>();

    private DependencyDigests() {}

    /** Returns the SHA-256 of each file, in input order. Throws if any file cannot be read. */
    static List<String> of(List<Path> files) throws IOException {
        String[] digests = new String[files.size()];
        List<Integer> missing = new ArrayList<>();
        List<Key> keys = new ArrayList<>(files.size());
        for (int i = 0; i < files.size(); i++) {
            BasicFileAttributes attrs = Files.readAttributes(files.get(i), BasicFileAttributes.class);
            Key key = new Key(files.get(i), attrs.size(), attrs.lastModifiedTime().to(java.util.concurrent.TimeUnit.NANOSECONDS), attrs.fileKey());
            keys.add(key);
            String known = MEMO.get(key);
            if (known != null) digests[i] = known; else missing.add(i);
        }
        List<byte[]> small = new ArrayList<>();
        List<Integer> smallIndex = new ArrayList<>();
        for (int index : missing) {
            if (keys.get(index).size() <= WHOLE_FILE_LIMIT) { small.add(Files.readAllBytes(files.get(index))); smallIndex.add(index); }
            else digests[index] = Hashing.sha256File(files.get(index));
        }
        String[] batch = Hashing.sha256Batch(small);
        for (int j = 0; j < batch.length; j++) digests[smallIndex.get(j)] = batch[j];
        for (int index : missing) MEMO.put(keys.get(index), digests[index]);
        return Arrays.asList(digests);
    }
}
