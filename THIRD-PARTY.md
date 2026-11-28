# Third-party components

The plugin itself is licensed under [MIT](LICENSE).

## aircompressor 2.0.3

- Project: <https://github.com/airlift/aircompressor>
- License: Apache License 2.0
- Artifact: `io.airlift:aircompressor:2.0.3`, packaged into the plugin archive as
  `lib/aircompressor-2.0.3.jar`
- Usage: pure Java Zstandard decompression for KTX2 `supercompressionScheme = 2`.

## Ported decoders

Parts of the decoding code are Kotlin ports of reference decoders. The ports keep the
integer arithmetic of the originals so that the output matches reference decoders
texel for texel.

### ASTC decoder

- Source: `android_astc_decomp.cpp` from the Android platform / Basis Universal
  (`BinomialLLC/basis_universal`, `encoder/3rdparty`), itself a port of the ARM
  ASTC decoder.
- License: Apache License 2.0
- Files: `decode/AstcDecoder.kt`, `decode/AstcCommon.kt`,
  `decode/AstcSequenceTables.kt`
- Usage: ASTC LDR decoding (all block footprints) and the shared string/partition
  helpers used by the UASTC decoder.

### UASTC decoder

- Source: `transcoder/basisu_transcoder.cpp` (`unpack_uastc`) from
  <https://github.com/BinomialLLC/basis_universal>.
- License: Apache License 2.0
- File: `decode/UastcDecoder.kt`

### ETC decoder

- Source: `external/etcdec/etcdec.cxx` (ETCPACK) from
  <https://github.com/KhronosGroup/KTX-Software>, © Ericsson AB.
- License: Apache License 2.0
- File: `decode/EtcDecoder.kt`

## Test data

The repository contains no game assets. Decoder tests build their fixtures on the fly
(`TestTextures.kt`); the optional PSNR check runs against textures supplied by the user
via `-Dktx.samples=<dir>` and never commits them.
