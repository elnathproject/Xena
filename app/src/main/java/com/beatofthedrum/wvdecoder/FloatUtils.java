/*
** FloatUtils.java
**
** Copyright (c) 2007 - 2013 Peter McQuillan
**
** All Rights Reserved.
**                       
** Distributed under the BSD Software License (see license.txt)  
**
** Changed for Xena (Elnath Project, 2026): float_values() is now the port of float_values() and
** float_values_nowvx() of WavPack 5 by David Bryant (unpack_floats.c, BSD license). The samples
** come out as the bits of 32-bit IEEE floats in the int buffer, as in the C library, with the
** extra bitstream when the block has one: the original returned them as 24-bit integers.
*/

package com.beatofthedrum.wvdecoder;

class FloatUtils
{


    static int read_float_info (WavpackStream wps, WavpackMetadata wpmd)
    {
        final int bytecnt = wpmd.byte_length;
        byte byteptr[] = wpmd.data;
        int counter = 0;


        if (bytecnt != 4)
            return Defines.FALSE;

        wps.float_flags = (short) (byteptr[counter] & 0xff);
        counter++;
        wps.float_shift = (short) (byteptr[counter] & 0xff);
        counter++;
        wps.float_max_exp = (short) (byteptr[counter] & 0xff);
        counter++;
        wps.float_norm_exp = (short) (byteptr[counter] & 0xff);
  
        return Defines.TRUE;
    }

    private static int setMantissa(int f, long v)
    {
        return (f & ~0x7fffff) | (int) (v & 0x7fffff);
    }

    private static int setExponent(int f, long v)
    {
        return (f & ~0x7f800000) | (int) ((v << 23) & 0x7f800000);
    }

    private static int setSign(int f, long v)
    {
        return (f & 0x7fffffff) | (int) ((v & 1) << 31);
    }

    static void float_values (WavpackStream wps, int[] values, long num_values, int bufferStartPos)
    {
        ExtraBits wvx = wps.wvx;

        if (wvx == null)
        {
            float_values_nowvx(wps, values, num_values, bufferStartPos);
            return;
        }

        int min_shifted_zeros = wps.float_min_shifted_zeros;
        int max_shifted_ones = wps.float_max_shifted_ones;
        int i = bufferStartPos;

        while (num_values-- > 0)
        {
            int shift_count = 0, exp = wps.float_max_exp;
            int outval = 0;
            int v = values[i];

            if (v == 0)
            {
                if ((wps.float_flags & Defines.FLOAT_ZEROS_SENT) != 0)
                {
                    if (wvx.getbit() != 0)
                    {
                        outval = setMantissa(outval, wvx.getbits(23));

                        if (exp >= 25)
                            outval = setExponent(outval, wvx.getbits(8));

                        outval = setSign(outval, wvx.getbit());
                    }
                    else if ((wps.float_flags & Defines.FLOAT_NEG_ZEROS) != 0)
                        outval = setSign(outval, wvx.getbit());
                }
            }
            else
            {
                v <<= (wps.float_shift & 0x1f);

                if (v < 0)
                {
                    v = -v;
                    outval = setSign(outval, 1);
                }

                if (v == 0x1000000)
                {
                    if (wvx.getbit() != 0)
                        outval = setMantissa(outval, wvx.getbits(23));

                    outval = setExponent(outval, 255);
                }
                else
                {
                    if (exp != 0)
                        while ((v & 0x800000) == 0 && --exp != 0)
                        {
                            shift_count++;
                            v <<= 1;
                        }

                    if ((shift_count &= 0x1f) != 0)
                    {
                        if ((wps.float_flags & Defines.FLOAT_SHIFT_ONES) != 0
                            || ((wps.float_flags & Defines.FLOAT_SHIFT_SAME) != 0 && wvx.getbit() != 0))
                            v |= (1 << shift_count) - 1;
                        else if ((wps.float_flags & Defines.FLOAT_SHIFT_SENT) != 0)
                        {
                            int mask = (1 << shift_count) - 1;
                            int num_zeros = 0;

                            if (max_shifted_ones != 0 && shift_count > max_shifted_ones)
                                num_zeros = shift_count - max_shifted_ones;

                            if (min_shifted_zeros > num_zeros)
                                num_zeros = (min_shifted_zeros > shift_count) ? shift_count : min_shifted_zeros;

                            if ((shift_count -= num_zeros) > 0)
                                v |= ((int) wvx.getbits(shift_count) << num_zeros) & mask;
                        }
                    }

                    outval = setMantissa(outval, v);
                    outval = setExponent(outval, exp);
                }
            }

            values[i++] = outval;
        }
    }

    private static void float_values_nowvx (WavpackStream wps, int[] values, long num_values, int bufferStartPos)
    {
        int i = bufferStartPos;

        while (num_values-- > 0)
        {
            int shift_count = 0, exp = wps.float_max_exp;
            int outval = 0;
            int v = values[i];

            if (v != 0)
            {
                v <<= (wps.float_shift & 0x1f);

                if (v < 0)
                {
                    v = -v;
                    outval = setSign(outval, 1);
                }

                if (v >= 0x1000000)
                {
                    while ((v & 0xf000000) != 0)
                    {
                        v >>= 1;
                        ++exp;
                    }
                }
                else if (exp != 0)
                {
                    while ((v & 0x800000) == 0 && --exp != 0)
                    {
                        shift_count++;
                        v <<= 1;
                    }

                    if ((shift_count &= 0x1f) != 0 && (wps.float_flags & Defines.FLOAT_SHIFT_ONES) != 0)
                        v |= (1 << shift_count) - 1;
                }

                outval = setMantissa(outval, v);
                outval = setExponent(outval, exp);
            }

            values[i++] = outval;
        }
    }

}
