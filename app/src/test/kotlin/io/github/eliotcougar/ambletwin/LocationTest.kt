package io.github.eliotcougar.ambletwin

import java.io.DataInputStream
import java.io.File
import java.time.*
import org.junit.Assert.*
import org.junit.Test

class LocationTest {
    private val home = Place(41.87874, -87.63596, "Home")
    private val chicago = ZoneId.of("America/Chicago")
    private val assets = File("src/main/assets")

    @Test
    fun coordinateSearch() {
        assertTrue(home.sameCoordinates(AddressSearch.parseCoordinates("41.87874, −87.63596")))
        assertTrue(home.sameCoordinates(AddressSearch.parseCoordinates("41.87874 -87.63596")))
        assertNull(AddressSearch.parseCoordinates("Portland, Oregon"))
        assertThrows(IllegalArgumentException::class.java) {
            AddressSearch.parseCoordinates("-91, 20")
        }
        assertThrows(IllegalArgumentException::class.java) { Place(Double.NaN, 0.0, "") }
    }

    @Test
    fun offlineTimeZonesAndGeoidUseTheBundledAssets() {
        fun at(latitude: Double, longitude: Double) =
            DataInputStream(assets.resolve("timezone/tzraster.bin").inputStream().buffered()).use {
                TimeZoneLookup.readZone(it, latitude, longitude)
            }
        assertEquals(chicago.id, at(home.latitude, home.longitude))
        assertEquals("Asia/Tokyo", at(35.6812, 139.7671))
        assertEquals("Europe/Paris", at(48.86, 2.34))
        val geoid = GeoidGrid.read(assets.resolve(GeoidGrid.ASSET).inputStream())
        assertTrue(geoid.offsetMeters(home) in -40.0..-30.0)
        assertEquals(
            geoid.offsetMeters(Place(0.0, 180.0, "")),
            geoid.offsetMeters(Place(0.0, -180.0, "")),
            1e-5,
        )
    }

    @Test
    fun tileBilinearInterpolationAndMissingHeight() {
        val pixels = IntArray(256 * 256)
        fun pixel(meters: Int) = 0xff000000.toInt() or ((32768 + meters) shl 8)
        val point = TerrainTile.Pixel(TerrainTile.Key(0, 0), 0.5, 0.5)
        assertTrue(TerrainTile.metersAt(pixels, point).isNaN())
        pixels[0] = pixel(-100)
        pixels[1] = pixel(200)
        pixels[256] = pixel(300)
        pixels[257] = pixel(400)
        assertEquals(200.0, TerrainTile.metersAt(pixels, point), 1e-8)
    }

    @Test
    fun radiusWalkingHonorsBudgetAcrossDateLineAndReturnsToItsAnchor() {
        val p = Place(0.0, 179.999, "A")
        val q = Place(0.0, -179.9, "B")
        val leg = RadiusWalk.cappedPath(p, q, 120_000)
        assertEquals(168.0, leg.meters(), 0.001)
        assertTrue(leg.end.longitude < 0)
        val target = MockTarget(p, 5000)
        var previous = p
        for (time in 0L..325000L step 1000) {
            val fix = RadiusWalk.timed(target, 5566L, 120000L, time, 325000L)
            assertTrue(GeoCircle.between(previous, fix.point).meters() <= 1.401)
            assertTrue(GeoCircle.between(p, fix.point).meters() <= target.radiusMeters)
            previous = fix.point
        }
        assertEquals(p, previous)
    }

    @Test
    fun reportedPointSpeedAndAccuracyStayBounded() {
        val gps = GpsVariation()
        repeat(1000) {
            assertTrue(gps.nextHorizontalAccuracy() in 2.5f..14f)
            assertTrue(gps.nextPointSpeed() in 0.04f..0.35f)
        }
    }

    @Test
    fun routeInterpolationAndEndHold() {
        val line = "}vbe|Asj~jCe@u@iDuF_@m@i}@qwA"
        val route = RoadRoute(home, home, line, 61000)
        assertEquals(route.first, route.positionAt(-1))
        assertTrue(route.speedAt(30000) > 0)
        assertFalse(route.first.sameCoordinates(route.positionAt(30000)))
        assertEquals(route.last, route.positionAt(61001))
        assertEquals(0f, route.speedAt(61001), 0f)
        assertThrows(IllegalArgumentException::class.java) { RoadRoute(home, home, "???", 10000) }
    }

    @Test
    fun chicagoSpringGapAndRepeatedHour() {
        assertEquals(
            Instant.parse("2026-03-08T08:00:00Z"),
            SchedulePlan.boundary(LocalDate.of(2026, 3, 8), 150, chicago),
        )
        assertEquals(
            Instant.parse("2026-11-01T06:30:00Z"),
            SchedulePlan.boundary(LocalDate.of(2026, 11, 1), 90, chicago),
        )
    }

    @Test
    fun lastLocalStopIsHeldAcrossAWeekendAndAnOvernightInterval() {
        val friday = ScheduleDays.specific(ScheduleDays.bit(DayOfWeek.FRIDAY))
        val night = Fixed("overnight", "a", 1380, 60, chicago, friday)
        val earlier = Fixed("morning", "b", 540, 600, chicago, ScheduleDays.WORKDAYS)
        val plan =
            SchedulePlan(
                listOf(night, earlier).map { SchedulePlan.Slot(it, MockTarget(home, 0)) },
                ScheduleDays.DEFAULT_WORKDAYS,
            )
        val sat = Instant.parse("2026-12-12T06:30:00Z")
        assertTrue(requireNotNull(plan.targetAt(sat)).inInterval)
        val held = requireNotNull(plan.targetAt(sat.plusSeconds(36 * 3600)))
        assertEquals("overnight", held.slot.entry.id)
        assertFalse(held.inInterval)
        assertEquals(Instant.parse("2026-12-14T15:00:00Z"), plan.nextStartAfter(sat)?.start)
    }
}
