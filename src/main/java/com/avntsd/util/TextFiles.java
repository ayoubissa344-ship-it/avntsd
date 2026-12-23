package com.avntsd.util;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** File decoding that tolerates legacy encodings: real C/C++ trees contain Latin-1 and other non-UTF-8 text. */
public final class TextFiles {
    private TextFiles() {}

    /** Decodes bytes as UTF-8, replacing malformed sequences with U+FFFD instead of failing. */
    public static String decodeLenient(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalStateException("unreachable with REPLACE actions", e);
        }
    }

    /** Reads a file as UTF-8, replacing malformed sequences. Valid UTF-8 round-trips exactly. */
    public static String readLenient(Path file) throws IOException {
        return decodeLenient(Files.readAllBytes(file));
    }
}
