Java WavPack decoder by Peter McQuillan, BSD license (LICENSE.txt), from
https://github.com/soiaf/Java-WavPack-decoder (commit e04c03ccc207). WavWriter.java (used only by
the original demo program) is left out. Xena uses it in
`com/ciccarelli/xena/formats/WavPackExtractor.kt`.

Changes for Xena, ported from the WavPack 5 C library by David Bryant (BSD license), so that float
and 32-bit integer files are decoded losslessly at their own resolution:

- the extra bitstream (ID_WVX_BITSTREAM and ID_WVX_NEW_BITSTREAM) is read: `ExtraBits.java`, and
  each block is read whole into memory first (`WavPackUtils.read_block`) to find it;
- `FloatUtils.float_values` returns the bits of IEEE floats, as the C library does, instead of
  24-bit integers; `WavpackIsFloat` and `WavpackGetFloatNormExp` tell the caller;
- `UnpackUtils.fixup_samples` follows the C version (extra low bits of 32-bit integers, sample count
  of false stereo blocks);
- the float and 32-bit info bytes are read unsigned.
