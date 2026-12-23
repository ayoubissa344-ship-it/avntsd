#!/bin/sh
# Prints the Clang flags that make plain char and wchar_t match the signed-char LP64 model, mirroring the
# frontend's normalization. Prints nothing when the compiler already matches or no combination works.
CXX="${CLANGXX:-clang++}"
ok() { # flags...
  out="$(echo | "$CXX" -dM -E -x c++ "$@" - 2>/dev/null)" || return 1
  echo "$out" | grep -q "__CHAR_UNSIGNED__" && return 1
  echo "$out" | grep -q "__WCHAR_UNSIGNED__" && return 1
  echo "$out" | grep -q "#define __WCHAR_TYPE__ int$" || return 1
  return 0
}
if ok; then exit 0; fi
for flags in "-fsigned-char -Xclang -fwchar-type=int -Xclang -fsigned-wchar" "-fsigned-char -Xclang -fwchar-type=int" "-fsigned-char -Xclang -fsigned-wchar" "-fsigned-char"; do
  # shellcheck disable=SC2086
  if ok $flags; then echo "$flags"; exit 0; fi
done
exit 0
