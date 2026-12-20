# Frost resources bundled by Xime

- Upstream: `gaboolic/rime-frost`
- Pinned commit: `f1bc68b308adcca916c51bcaad25a267876e6efe`
- License: GPL-3.0-or-later; see `LICENSE`.
- Imported: 2026-10-12.

## Included runtime dependencies

- Official full-pinyin schema `rime_frost.schema.yaml` and official Flypy schema `rime_frost_double_pinyin_flypy.schema.yaml`.
- The base dictionary's core imports under `rime_frost_data/cn_dicts/`.
- The 23 optional cell dictionaries are packaged in `Xime-Frost-Cell-Dictionaries.zip` and imported as `rime_frost_cells`.
- Both active English tables imported by the bundled `rime_frost_melt_eng.dict.yaml`, plus the English translator dictionary itself.
- Exact-match Chinese-English tables under `rime_frost_data/en_dicts/` from the same pinned snapshot. Full pinyin and Flypy use their respective tables. Mixed mode queries both. The small `cn_en_radical.txt` index is derived from lowercase u-prefixed entries in `cn_en.txt` because full pinyin consumes the u prefix for radical lookup.
- Radical lookup and auxiliary-code dictionaries, the Frost custom-phrase seed, and the referenced `rime_frost_symbols_v.yaml`.
- Fourteen referenced Frost Lua modules and `lua/rime_frost_aux_code/moqi_aux_code.txt`.
- Six referenced OpenCC configurations and their text/binary dictionaries.

Dictionary imports, Lua module names, custom-phrase storage, and OpenCC filenames are namespaced so deployment does not replace Xime's Wubi resources or a user's `custom_phrase.txt`. The schemas configure their translators and dictionaries inline, so the three upstream `schema/dependencies` entries were removed: the pinned upstream snapshot does not ship those dependency schema files, and the required data is already bundled directly.

## Mixed full pinyin and Flypy

`rime_frost_mixed_flypy.schema.yaml` keeps one script translator, one mixed prism and the shared `rime_frost` dictionary. The speller saves a marked copy of each complete pinyin syllable, applies the official Flypy algebra in its original order and removes the marks after transliteration. Each syllable can use either complete spelling. This avoids intermediate forms such as `veng` for `zheng` competing with the two-syllable Flypy word `ve` + `ng` (这能). Unofficial partial conversions within a single syllable no longer act as aliases.

The calculator skips bare letter sequences such as `vsgo` unless they name numeric constants. This keeps ordinary Flypy input out of Lua evaluation while retaining expressions such as `V1+2` and `Vcos(0)`.

The Android instrumented RimeDictionaryPackCompatibilityTest checks mixed syllables, correction by backspace, candidate uniqueness and selection in one session.

The pack omits the commented-out Tencent dictionary, unrelated schemas, and unreferenced optional dictionaries/configurations. `default.yaml` remains owned by Xime. Updates use a per-file content manifest and preserve user-modified files.
