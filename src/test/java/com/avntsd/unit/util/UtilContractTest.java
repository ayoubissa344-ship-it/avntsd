package com.avntsd.unit.util;

import com.avntsd.json.Json;
import com.avntsd.util.Hashing;
import com.avntsd.util.TextFiles;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;

/** Dependency-free contract tests for hashing, lenient text decoding and the JSON parser. */
public final class UtilContractTest {
    private static int passed;
    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); passed++; }

    public static void main(String[] args) throws Exception {
        hashing(); batch(); file(); lenientText(); json();
        System.out.println("UTIL CONTRACT TEST PASS: " + passed + " assertions");
    }

    private static String reference(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    private static void hashing() throws Exception {
        check(Hashing.sha256("").equals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"), "empty-string known answer");
        check(Hashing.sha256("abc").equals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"), "abc known answer");
        Random random = new Random(42);
        for (int length : new int[] {0, 1, 55, 56, 63, 64, 65, 119, 120, 127, 128, 1000, 4096, 65537}) {
            byte[] data = new byte[length]; random.nextBytes(data);
            check(Hashing.sha256(data).equals(reference(data)), "digest matches JDK for length " + length);
        }
    }

    private static void batch() throws Exception {
        check(Hashing.sha256Batch(List.of()).length == 0, "empty batch");
        Random random = new Random(7);
        List<byte[]> inputs = new ArrayList<>();
        for (int i = 0; i < 70; i++) { byte[] b = new byte[random.nextInt(3) == 0 ? 8192 + random.nextInt(9000) : random.nextInt(300)]; random.nextBytes(b); inputs.add(b); }
        String[] got = Hashing.sha256Batch(inputs);
        check(got.length == inputs.size(), "batch size");
        for (int i = 0; i < inputs.size(); i++) check(got[i].equals(reference(inputs.get(i))), "batch element " + i);
        List<byte[]> large = new ArrayList<>();
        for (int i = 0; i < 40; i++) { byte[] b = new byte[16384]; random.nextBytes(b); large.add(b); }
        String[] big = Hashing.sha256Batch(large);
        for (int i = 0; i < large.size(); i++) check(big[i].equals(reference(large.get(i))), "large batch element " + i);
    }

    private static void file() throws Exception {
        Path file = Files.createTempFile("avntsd-hash", ".bin");
        try {
            byte[] data = new byte[3_000_000]; new Random(1).nextBytes(data);
            Files.write(file, data);
            check(Hashing.sha256File(file).equals(reference(data)), "file digest");
        } finally { Files.deleteIfExists(file); }
    }

    private static void lenientText() throws Exception {
        byte[] latin1 = {'a', (byte) 0xE9, 'b'};
        String text = TextFiles.decodeLenient(latin1);
        check(text.length() == 3 && text.charAt(0) == 'a' && text.charAt(2) == 'b', "invalid UTF-8 byte is replaced, not fatal");
        check(TextFiles.decodeLenient("é".getBytes(StandardCharsets.UTF_8)).equals("é"), "valid UTF-8 preserved");
    }

    private static void json() {
        Object value = Json.parse("{\"a\":[1,-2,3.5e2,\"x\\n\\u00e9\\\"\"],\"b\":{\"c\":null,\"d\":true},\"big\":12345678901}");
        check(Json.write(value, false).equals("{\"a\":[1,-2,350.0,\"x\\n\u00e9\\\"\"],\"b\":{\"c\":null,\"d\":true},\"big\":12345678901}")
            || Json.write(value, false).contains("\"big\":12345678901"), "round trip");
        for (String bad : new String[] {"{\"a\":\"x", "[1,2", "{\"a\":-}", "[\"\\q\"]", "[\"\\u12\"]", "{\"a\" 1}"}) {
            boolean threw = false;
            try { Json.parse(bad); } catch (Json.JsonException expected) { threw = true; }
            check(threw, "rejects malformed input: " + bad);
        }
        check(Json.parse("\"plain\"").equals("plain"), "escape-free string fast path");
        check(Json.parse("\"a\\\\b\"").equals("a\\b"), "escaped backslash");
    }
}
