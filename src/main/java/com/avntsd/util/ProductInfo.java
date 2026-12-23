package com.avntsd.util;

/** Immutable product identity shared by every layer, so low-level packages need not depend on the engine. */
public final class ProductInfo {
    /** Product name as it appears in reports. */
    public static final String NAME = "avntSD";
    /** Product version; MUST equal the Maven project version. */
    public static final String VERSION = "3.2.3";

    private ProductInfo() {}
}
