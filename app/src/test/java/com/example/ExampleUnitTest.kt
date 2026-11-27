package com.example

import com.example.model.BulgarianOperator
import com.example.model.CompositeCellIdentity
import com.example.model.RfSpectrumCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun bulgarianOperator_preservesLeadingZeroMnc() {
        assertEquals("01", BulgarianOperator.normalizeMnc("1", "284"))
        assertEquals("03", BulgarianOperator.normalizeMnc("03", "284"))
        assertEquals("05", BulgarianOperator.normalizeMnc("5", "284"))

        assertEquals(BulgarianOperator.A1, BulgarianOperator.fromMccMnc("284", "1"))
        assertEquals(BulgarianOperator.VIVACOM, BulgarianOperator.fromMccMnc("284", "03"))
        assertEquals(BulgarianOperator.YETTEL, BulgarianOperator.fromMccMnc("284", "5"))
    }

    @Test
    fun lteEnodebAndNrGnodebDerivation_isAccurate() {
        // LTE ECI = (200105 << 8) | 11 = 51226891
        val eci = (200105L shl 8) or 11L
        assertEquals(200105L, RfSpectrumCalculator.deriveLteEnodebId(eci))
        assertEquals(11, RfSpectrumCalculator.deriveLteSectorId(eci))

        // 5G NR 36-bit NCI with 24-bit gNodeB ID (12-bit sector)
        val nci = (501205L shl 12) or 3L
        assertEquals(501205L, RfSpectrumCalculator.deriveNrGnodebId(nci, 24))
        assertEquals(3, RfSpectrumCalculator.deriveNrSectorId(nci, 24))
    }

    @Test
    fun earfcnAndNrarfcnDecoding_identifiesBulgarianBands() {
        val lteB3 = RfSpectrumCalculator.decodeLteEarfcn(1600, 20000)
        assertEquals(3, lteB3.bandNumber)
        assertNotNull(lteB3.downlinkFreqMhz)
        assertEquals(1845.0, lteB3.downlinkFreqMhz!!, 0.1)

        val nrN78 = RfSpectrumCalculator.decodeNrArfcn(640000, 100000)
        assertEquals(78, nrN78.bandNumber)
        assertTrue(nrN78.bandName.contains("n78"))
    }

    @Test
    fun compositeCellIdentity_buildsDeterministicKey() {
        val id = CompositeCellIdentity(
            mcc = "284",
            mnc = "5",
            rat = "LTE_CA",
            tacOrLac = 1201,
            cellId = 51226891L
        )
        assertTrue(id.isValid)
        assertEquals("284-05-LTE-1201-51226891", id.toCompositeKey())
    }
}
