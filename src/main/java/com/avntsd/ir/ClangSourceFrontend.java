package com.avntsd.ir;

import java.io.IOException;

/** {@link Frontend} for C17 and C++17 sources, backed by Clang's JSON AST. */
public final class ClangSourceFrontend implements Frontend {
    /** Registry identifier of this frontend. */
    public static final String ID = "clang";

    @Override public String id() { return ID; }

    @Override
    public FrontendResult generate(FrontendRequest request) throws IOException {
        return ClangFrontend.generate(request.project(), request.compiler(),
                request.compilerArguments(), request.compileCommands());
    }
}
