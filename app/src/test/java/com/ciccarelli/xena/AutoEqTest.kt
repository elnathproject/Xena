package com.ciccarelli.xena

import com.ciccarelli.xena.eq.AutoEq
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** AutoEq index and ParametricEQ.txt parsing, and the response of the filters. */
class AutoEqTest {
    private val index = """
        # Index
        This is a list of all equalization profiles.

        - [Sennheiser HD 600](./oratory1990/over-ear/Sennheiser%20HD%20600) by oratory1990
        - [Sennheiser HD 600](./crinacle/GRAS%2043AG-7%20over-ear/Sennheiser%20HD%20600) by crinacle on GRAS 43AG-7
        - [1MORE Aero (ANC Off)](./HypetheSonics/GRAS%20RA0045%20in-ear/1MORE%20Aero%20(ANC%20Off)) by HypetheSonics on GRAS RA0045
    """.trimIndent()

    // Sennheiser HD 600 by oratory1990, as published by AutoEq.
    private val hd600 = """
        Preamp: -6.3 dB
        Filter 1: ON LSC Fc 105 Hz Gain 6.5 dB Q 0.70
        Filter 2: ON PK Fc 125 Hz Gain -2.7 dB Q 0.55
        Filter 3: ON PK Fc 8445 Hz Gain 3.3 dB Q 1.61
        Filter 4: ON PK Fc 522 Hz Gain 0.7 dB Q 1.02
        Filter 5: ON PK Fc 1298 Hz Gain -1.2 dB Q 2.14
        Filter 6: ON HSC Fc 10000 Hz Gain -3.1 dB Q 0.70
        Filter 7: ON PK Fc 3158 Hz Gain -1.8 dB Q 3.67
        Filter 8: ON PK Fc 2166 Hz Gain 0.9 dB Q 3.32
        Filter 9: ON PK Fc 6639 Hz Gain 2.2 dB Q 5.82
        Filter 10: ON PK Fc 5433 Hz Gain -1.2 dB Q 5.70
    """.trimIndent()

    @Test
    fun index() {
        val p = AutoEq.parseIndex(index)
        assertEquals(3, p.size)
        assertEquals(AutoEq.Profile("Sennheiser HD 600", "oratory1990", "oratory1990/over-ear/Sennheiser%20HD%20600"), p[0])
        assertEquals("crinacle on GRAS 43AG-7", p[1].source)
        assertEquals("1MORE Aero (ANC Off)", p[2].name)
        assertEquals("HypetheSonics/GRAS%20RA0045%20in-ear/1MORE%20Aero%20(ANC%20Off)", p[2].path)
    }

    @Test
    fun parametricUrl() {
        assertEquals(
            "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results/oratory1990/over-ear/" +
                "Sennheiser%20HD%20600/Sennheiser%20HD%20600%20ParametricEQ.txt",
            AutoEq.parseIndex(index)[0].parametricUrl,
        )
    }

    @Test
    fun parametric() {
        val eq = AutoEq.parseParametric(hd600)
        assertEquals(-6.3, eq.preampDb, 1e-9)
        assertEquals(10, eq.filters.size)
        assertEquals(AutoEq.Filter(AutoEq.Type.LOW_SHELF, 105.0, 6.5, 0.70), eq.filters[0])
        assertEquals(AutoEq.Type.PEAK, eq.filters[1].type)
        assertEquals(AutoEq.Filter(AutoEq.Type.HIGH_SHELF, 10000.0, -3.1, 0.70), eq.filters[5])
    }

    @Test
    fun skipsFiltersThatAreOff() {
        val eq = AutoEq.parseParametric("Preamp: -1 dB\nFilter 1: OFF PK Fc 100 Hz Gain 3 dB Q 1\nFilter 2: ON PK Fc 200 Hz Gain 1 dB Q 1")
        assertEquals(1, eq.filters.size)
        assertEquals(200.0, eq.filters[0].fc, 1e-9)
    }

    @Test
    fun peakHasItsGainAtTheCentreAndNoneFarAway() {
        val b = AutoEq.biquad(AutoEq.Filter(AutoEq.Type.PEAK, 1000.0, -3.0, 1.5), 48000.0)!!
        assertEquals(-3.0, b.gainDb(1000.0, 48000.0), 1e-6)
        assertEquals(0.0, b.gainDb(100.0, 48000.0), 0.05)
        assertEquals(0.0, b.gainDb(10000.0, 48000.0), 0.05)
    }

    @Test
    fun shelvesReachTheirGainOnTheirSide() {
        val low = AutoEq.biquad(AutoEq.Filter(AutoEq.Type.LOW_SHELF, 105.0, 6.5, 0.7), 44100.0)!!
        assertEquals(6.5, low.gainDb(10.0, 44100.0), 0.05)
        assertEquals(3.25, low.gainDb(105.0, 44100.0), 1e-6) // half the gain at the corner
        assertEquals(0.0, low.gainDb(5000.0, 44100.0), 0.01)
        val high = AutoEq.biquad(AutoEq.Filter(AutoEq.Type.HIGH_SHELF, 10000.0, -3.1, 0.7), 48000.0)!!
        assertEquals(-3.1, high.gainDb(23900.0, 48000.0), 0.05)
        assertEquals(-1.55, high.gainDb(10000.0, 48000.0), 1e-6)
        assertEquals(0.0, high.gainDb(200.0, 48000.0), 0.01)
    }

    @Test
    fun filterAboveNyquistIsSkipped() {
        assertNull(AutoEq.biquad(AutoEq.Filter(AutoEq.Type.PEAK, 25000.0, 3.0, 1.0), 44100.0))
    }
}
