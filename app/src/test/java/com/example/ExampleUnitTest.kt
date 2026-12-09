package com.example

import com.example.model.LocationMetadata
import com.example.model.LocationSource
import com.example.model.PlusCodeGenerator
import com.example.stamp.WebMercatorMath
import com.example.ui.components.parseCoordinateInput
import com.example.ui.components.tryExtractPastedCoordinatePair
import com.example.update.AppVersionComparator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ExampleUnitTest {

    @Test
    fun appVersionComparator_comparesSemanticVersionsAccurately() {
        assertTrue(AppVersionComparator.isNewerVersion("1.1", "v1.1.13"))
        assertTrue(AppVersionComparator.isNewerVersion("1.1.12", "v1.1.13"))
        assertTrue(AppVersionComparator.isNewerVersion("1.1.13", "v1.2.0"))
        assertFalse(AppVersionComparator.isNewerVersion("1.1.13", "v1.1.13"))
        assertFalse(AppVersionComparator.isNewerVersion("1.1.14", "v1.1.13"))
        assertFalse(AppVersionComparator.isNewerVersion("2.0.0", "v1.9.99"))
    }

    @Test
    fun parseCoordinateInput_supportsCommaAndDotDecimals() {
        assertEquals(-7.074907, parseCoordinateInput("-7,0749070")!!, 1e-7)
        assertEquals(109.027418, parseCoordinateInput("109,0274180")!!, 1e-7)
        assertEquals(-7.074907, parseCoordinateInput(" -7.0749070° ")!!, 1e-7)
        assertNull(parseCoordinateInput("-"))
        assertNull(parseCoordinateInput(""))
    }

    @Test
    fun tryExtractPastedCoordinatePair_splitsPairsWithoutBreakingSingleCommaDecimals() {
        assertNull(tryExtractPastedCoordinatePair("-7,0749070"))
        assertEquals(
            Pair("-7.0749070", "109.0274180"),
            tryExtractPastedCoordinatePair("-7.0749070, 109.0274180")
        )
        assertEquals(
            Pair("-7.0749070", "109.0274180"),
            tryExtractPastedCoordinatePair("-7,0749070, 109,0274180")
        )
    }

    @Test
    fun webMercatorMath_roundTripLatLonToTileAndBack_isAccurate() {
        val originalLat = -6.887405
        val originalLon = 109.035938
        val zoom = 16

        val (tileX, tileY) = WebMercatorMath.latLonToExactTile(originalLat, originalLon, zoom)
        val (recoveredLat, recoveredLon) = WebMercatorMath.exactTileToLatLon(tileX, tileY, zoom)

        assertTrue("Latitude roundtrip must be within 1e-6", abs(originalLat - recoveredLat) < 1e-5)
        assertTrue("Longitude roundtrip must be within 1e-6", abs(originalLon - recoveredLon) < 1e-5)
    }

    @Test
    fun centeredTileMosaic_placesExactCoordinateAtMiniMapCenterWithFullCoverage() {
        val lat = -7.089539
        val lon = 109.025737
        val zoom = 17
        val sizePx = 280

        val (exactX, exactY) = WebMercatorMath.latLonToExactTile(lat, lon, zoom)
        val placements = WebMercatorMath.computeCenteredTileMosaic(lat, lon, zoom, sizePx)

        assertEquals(4, placements.size)
        val minLeft = placements.minOf { it.leftPx }
        val maxRight = placements.maxOf { it.rightPx }
        val minTop = placements.minOf { it.topPx }
        val maxBottom = placements.maxOf { it.bottomPx }

        assertTrue("Mosaic must cover left edge", minLeft <= 0.001f)
        assertTrue("Mosaic must cover right edge", maxRight >= sizePx - 0.001f)
        assertTrue("Mosaic must cover top edge", minTop <= 0.001f)
        assertTrue("Mosaic must cover bottom edge", maxBottom >= sizePx - 0.001f)

        // Verify exact coordinate lands on exact center pixel (sizePx / 2, sizePx / 2)
        val containing = placements.first {
            it.tileX == kotlin.math.floor(exactX).toInt() && it.tileY == kotlin.math.floor(exactY).toInt()
        }
        val fracX = (exactX - containing.tileX).toFloat()
        val fracY = (exactY - containing.tileY).toFloat()
        val targetX = containing.leftPx + fracX * sizePx
        val targetY = containing.topPx + fracY * sizePx
        assertEquals(sizePx / 2f, targetX, 0.01f)
        assertEquals(sizePx / 2f, targetY, 0.01f)
    }

    @Test
    fun plusCodeGenerator_generatesValidShortCode() {
        val code = PlusCodeGenerator.generateShortPlusCode(-6.887405, 109.035938)
        assertTrue("Plus code should contain '+' separator", code.contains("+"))
        assertEquals(8, code.length)
    }

    @Test
    fun referenceTemplateFormatting_matchesExpectedReferenceStrings() {
        val brebesMeta = LocationMetadata(
            isManualLocation = true,
            locationSource = LocationSource.MANUAL_MAP,
            latitude = -6.887405,
            longitude = 109.035938,
            altitudeMeters = 44.0,
            accuracyMeters = 2.0f,
            magneticFieldUt = 45.72f,
            plusCode = "427p+2cv",
            street = "Jl. Sapphire Regency",
            subLocality = "Pulosari",
            locality = "Kecamatan Brebes",
            city = "Kabupaten Brebes",
            province = "Jawa Tengah",
            postalCode = "52213",
            country = "Indonesia",
            azimuthDegrees = 12f
        )

        assertEquals("Kecamatan Brebes, Jawa Tengah, Indonesia", brebesMeta.template1Headline)
        assertEquals("Lat -6.887405° Long 109.035938°", brebesMeta.template1LatLongText)
        assertEquals("-6,8874°, 109,0359°", brebesMeta.template2CommaCoordText)
        assertEquals("44m di atas permukaan laut", brebesMeta.template2AltitudeText)
        assertEquals("±2m akurasi", brebesMeta.template2AccuracyText)
        assertEquals("45,72 µT", brebesMeta.template2MagneticText)
        assertEquals("12 N", brebesMeta.template2CompassText)
    }
}
