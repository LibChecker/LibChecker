# Packaged language fixtures

These are tiny unsigned, resource-only APKs (with a .zip extension). They were
linked together by Android SDK Build Tools 37.0.0, not by the parser under test.
Use `aapt2 dump resources base.zip` and `aapt2 dump resources canada.zip` to
inspect the reference entries.

- The base manifest declares package `test.packaged.languages`, version 1,
  minimum SDK 33, and `android:localeConfig="@xml/declared_languages"`.
  That XML declares `fr`, `fr-CA`, `fi`, and `it`.
- Default resources contain three strings (`title`, `description`, and
  `alias` pointing to `title`) plus a color. French overrides `title` and
  explicitly repeats the alias; `fr-land` overrides the same title again.
  `zh-Hant` and `fil-419` each override the title. Finnish overrides only
  the color, and Italian has no entries.
- The `config.fr_rCA` split contains only the `fr-CA` description.

Link with `--enable-sparse-encoding --enable-compact-entries --no-resource-deduping`
and `--split canada.zip:fr-rCA` (use a semicolon instead of a colon on Windows).
Disabling deduplication preserves the explicit French alias.

`declarations.zip` and `declaration-split.zip` are a second pair, linked
with the same tools and the additional options `--no-xml-namespaces`,
`--no-resource-removal` and a `v34` split instead of `fr-rCA`. The base
declares `@string/french_alias`, `it`, and `ca-ES-VALENCIA`. The alias
references `@string/french_tag`, whose only value (`fr`) is in the split.
The base includes one explicit `ca-ES-valencia` string. Inspect
`aapt2 dump xmltree --file res/xml/declarations.xml declarations.zip`:
the language names retain their framework attribute ID but not its namespace.

`default-language.zip` declares `en-US`, `en`, `fr`, and `it` in both
`xml/locales.xml` and `xml-v35/locales.xml`. Only the first XML specifies
`android:defaultLocale="@string/primary"`. This references `@string/english`,
whose value is `en-US`. Both strings and a title are unqualified. Only the
title has English and French overrides. The APK was linked with
`--no-xml-namespaces --no-resource-removal --no-resource-deduping`.
