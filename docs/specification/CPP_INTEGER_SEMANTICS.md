# C++ Integral Conversion Semantics

## Purpose

Specifies the target-specific integral type profile, integral conversions and their SMT bit-vector encoding.

## Scope

`CppIntegerModel` defines a target-specific LP64 integral type profile and
`TypedSmtLib` encodes represented typed expressions as SMT bit-vectors. The
profile now exposes explicit C++20 integral conversions in addition to
integral promotions and usual arithmetic conversions.

This is not the complete C++ type system. It does not yet cover floating-point
conversions, enumeration promotion/conversion, user-defined conversions,
overload resolution, literal suffix/radix typing, extended integer types,
implementation-defined target variations beyond the selected LP64 profile, or
every operator and expression category.

## Integral conversion

For a non-boolean destination type of width \(N\), the conversion first takes
the source value modulo \(2^N\):

\[
r = x \bmod 2^N, \qquad 0 \le r < 2^N
\]

For an unsigned destination, the result is \(r\). For a signed destination,
the result is the unique congruent value in the destination signed range:

\[
convert_N(x)=
\begin{cases}
r-2^N & r \ge 2^{N-1} \\
r & r < 2^{N-1}
\end{cases}
\]

Conversion to `bool` is separate:

\[
convert_{bool}(x)=\begin{cases}0 & x=0\\1 & x\ne0\end{cases}
\]

The model reports whether the result was exact, modulo-reduced, or boolean
normalized. It rejects a source value that is not representable by its declared
source type; silently accepting an invalid source state would corrupt every
later conversion.

## Promotions and usual arithmetic conversions

Integral promotions are applied before the usual arithmetic conversions.
For the selected LP64 profile, `bool`, `char`, `signed char`, `unsigned char`,
`short`, `unsigned short`, `char8_t`, and `char16_t` promote to `int` because
`int` can represent their complete ranges. In this profile, `wchar_t` promotes
to `int`, while `char32_t` promotes to `unsigned int`, matching the modeled
underlying types and their representable ranges. Wider standard integer types
retain their rank. Mixed signed/unsigned operands then follow the rank and
representable-range rules in `TargetModel.usualArithmeticType`. A pairwise
16-type matrix checks symmetry and boundary conversion behavior, while 256
Clang C++20 differential assertions check the selected common type for every
ordered pair. These checks apply to the selected LP64 target profile.

## SMT correspondence

`ClangFrontend` now reads the typed AST rather than stripping cast wrappers from source text. Supported `ImplicitCastExpr`, `CStyleCastExpr`, `CXXStaticCastExpr`, and `CXXFunctionalCastExpr` nodes become explicit `Expr.Cast` nodes in the IR. The IR expression parser round-trips this internal cast notation.

`TypedSmtLib` represents each typed integer as an \(N\)-bit vector. Conversion
uses truncation for narrowing and sign- or zero-extension for widening. Equal
width signed/unsigned conversions preserve the bit pattern. Boolean conversion
uses a zero comparison and an `ite` result. Signed arithmetic operations add
separate definedness predicates where currently implemented.

## Regression evidence

The analysis-domain and Clang integration contract suites check:

- signed-to-unsigned modulo conversion;
- out-of-range unsigned-to-signed C++20 congruent conversion;
- nonzero-to-`bool` normalization;
- promotion of an `unsigned char` value to `int`;
- implicit, C-style, `static_cast`, and functional integral casts preserved from Clang AST through IR loading into typed SMT encoding;
- exhaustive 8-bit add/subtract differential cases; and
- selected SMT overflow proof/counterexample cases;
- conversion, promotion and common-type assertions across the 16 standard integer spellings;
- Clang C++20 differential checks for every ordered pair of those types, including `wchar_t` and `char32_t` integral promotions.

These checks validate this implemented integral subset. They do not establish
coverage of all C++ conversions or operators.
