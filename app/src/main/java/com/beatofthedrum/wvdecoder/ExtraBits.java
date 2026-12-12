/*
** ExtraBits.java
**
** Added for Xena (Elnath Project, 2026), under the BSD license of this decoder (LICENSE.txt).
** Ported from WavPack 5 by David Bryant (BSD license): init_wvx_bitstream() in open_utils.c and
** the getbit()/getbits() macros of wavpack_local.h.
*/

package com.beatofthedrum.wvdecoder;

/**
 * The "extra" bitstream of a WavPack block (ID_WVX_BITSTREAM or ID_WVX_NEW_BITSTREAM): the bits that
 * 32-bit float data and integer data wider than 24 bits need to be decoded losslessly. The original
 * Java decoder skipped it, so those files were decoded with the low bits missing.
 *
 * Bits are read least significant first, byte after byte, as the C library reads its 16-bit words
 * on a little-endian machine. Reading past the end returns zeros and sets [error].
 */
final class ExtraBits
{
    private final byte[] data;
    private int pos;
    private final int end;
    private long acc;
    private int count;
    boolean error;
    final long crc;

    private ExtraBits(byte[] data, int start, int end, long crc)
    {
        this.data = data;
        this.pos = start;
        this.end = end;
        this.crc = crc;
    }

    int getbit()
    {
        return (int) getbits(1);
    }

    /** The next [nbits] bits (0 to 32) as an unsigned number. */
    long getbits(int nbits)
    {
        if (nbits <= 0)
            return 0;

        while (count < nbits)
        {
            int b = 0;

            if (pos < end)
                b = data[pos++] & 0xff;
            else
                error = true;

            acc |= (long) b << count;
            count += 8;
        }

        long value = acc & ((1L << nbits) - 1);
        acc >>>= nbits;
        count -= nbits;
        return value;
    }

    /**
     * Looks in the whole block [block] (the bytes after the 32-byte header) for the extra bitstream
     * and opens it, reading the fields that the new format puts at its start into [wps]. Null when the
     * block has none.
     */
    static ExtraBits find(byte[] block, WavpackStream wps)
    {
        if (block == null)
            return null;

        int p = 0;

        while (p + 2 <= block.length)
        {
            int id = block[p] & 0xff;
            int length = (block[p + 1] & 0xff) << 1;
            int header = 2;

            if ((id & Defines.ID_LARGE) != 0)
            {
                if (p + 4 > block.length)
                    return null;

                length += ((block[p + 2] & 0xff) << 9) + ((block[p + 3] & 0xff) << 17);
                header = 4;
            }

            int start = p + header;
            int byteLength = (id & Defines.ID_ODD_SIZE) != 0 ? length - 1 : length;
            int base = id & ~(Defines.ID_LARGE | Defines.ID_ODD_SIZE);

            if (start + length > block.length)
                return null;

            if ((base == Defines.ID_WVX_BITSTREAM || base == Defines.ID_WVX_NEW_BITSTREAM)
                && byteLength > 4 && (byteLength & 1) == 0)
            {
                long crc = (block[start] & 0xffL) | (block[start + 1] & 0xffL) << 8
                    | (block[start + 2] & 0xffL) << 16 | (block[start + 3] & 0xffL) << 24;
                ExtraBits bits = new ExtraBits(block, start + 4, start + byteLength, crc);

                if (base == Defines.ID_WVX_NEW_BITSTREAM)
                {
                    if ((wps.wphdr.flags & Defines.FLOAT_DATA) != 0)
                    {
                        wps.float_min_shifted_zeros = (int) bits.getbits(5) & 0x1f;
                        wps.float_max_shifted_ones = (int) bits.getbits(5) & 0x1f;
                    }
                    else
                        wps.int32_max_width = (int) bits.getbits(5) & 0x1f;
                }

                return bits;
            }

            p = start + length;
        }

        return null;
    }
}
