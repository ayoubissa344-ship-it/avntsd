# avntSD Brand Asset

## Purpose

Defines the canonical product logo asset and the rules for using it.

## Scope

Covers the SVG asset and its use by the Control Room and the documentation.

![avntSD official logo](../../src/main/resources/web/assets/avntSD-logo.svg)

## Canonical asset

- **Product:** avntSD
- **Asset:** `src/main/resources/web/assets/avntSD-logo.svg`
- **Format:** SVG
- **Role:** Official product mark supplied by the project owner
- **Web path:** `/assets/avntSD-logo.svg`

The SVG is retained as a source asset and served directly by the Local Control Room. The bundled HTML references this canonical asset rather than embedding a separately redrawn logo.

## Usage rules

1. Keep the canonical SVG in the path above so the application and documentation resolve the same asset.
2. Do not redraw, recolor, crop, simplify, or substitute the mark without an explicit brand decision.
3. Preserve the file as SVG in source distributions; raster previews may be generated for contexts that cannot render SVG, but they are not replacements for the canonical source.
4. Reference the asset by relative path from Markdown documents or by `/assets/avntSD-logo.svg` inside the local web application.

This document records asset placement and handling only. It does not create a trademark, copyright, or software license grant.
