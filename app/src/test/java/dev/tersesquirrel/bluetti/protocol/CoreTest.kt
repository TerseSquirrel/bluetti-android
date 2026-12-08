package dev.tersesquirrel.bluetti.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Ported from the desktop app's tests/test_core.py. */
class CoreTest {
    @Test
    fun modelFromName() {
        assertEquals("Elite 200 V2", Devices.modelFromName("Elite 200 V22439000498574"))
        assertEquals("E200V2", Devices.modelFromName("E200V22512004479393"))
        assertEquals("PR200V2", Devices.modelFromName("PR200V22513003331388"))
        assertEquals("AC200PL", Devices.modelFromName("AC200PL2425000061395"))
        assertEquals("AC180P", Devices.modelFromName("AC180P2425000061395"))
        assertEquals("EL100V2", Devices.modelFromName("EL100V22400000000001"))
        assertEquals("Handsfree 1", Devices.modelFromName("Handsfree 12345"))
        assertNull(Devices.modelFromName("Elite 200 V2"))
        assertNull(Devices.modelFromName("JBL TUNE FLEX-LE"))
        assertNull(Devices.modelFromName(null))
    }

    @Test
    fun allModelsBuild() {
        assertEquals(32, Devices.supportedModels.size) // 29 from bluetti-bt-lib + 3 Elite 200 V2 names
        for (model in Devices.supportedModels) {
            val d = Devices.build(model)
            assertNotNull(model, d)
            d!!
            assertTrue(model, d.fields.any { it.name == "total_battery_percent" })
            assertEquals(model, d.model)
            assertTrue(model, planReads(d).all { (_, count) -> count in 1..32 })
        }
    }

    @Test
    fun elite200V2Profile() {
        val device = Devices.build("Elite 200 V2")!!
        val names = device.fields.map { it.name }.toSet()
        assertTrue(names.containsAll(setOf("total_battery_percent", "ac_input_power", "dc_output_power", "ctrl_ac", "ctrl_dc")))
        assertTrue(device.switchFields.map { it.name }.containsAll(listOf("ctrl_ac", "ctrl_dc")))
        val reads = planReads(device)
        assertEquals(102 to 3, reads[0])
        assertTrue((140 to 7) in reads)
        assertEquals("Elite 200 V2", Devices.displayName("E200V2"))
        assertEquals(2073.6, Devices.capacityWh("Elite 200 V2")!!, 0.0)
    }

    @Test
    fun parseEliteRegisters() {
        // Values captured from a real Elite 200 V2 (registers 100-109).
        val device = Devices.build("Elite 200 V2")!!
        val words = intArrayOf(3997, 0, 99, 0, 5994, 5994, 0, 1, 1, 0)
        val payload = ByteArray(words.size * 2) { i -> (if (i % 2 == 0) words[i / 2] shr 8 else words[i / 2]).toByte() }
        val values = device.parse(100, payload)
        assertEquals(99, values["total_battery_percent"])
        val r = Reading.fromValues("Elite 200 V2", values)
        assertEquals(99.0, r.soc!!, 0.0)
        assertNull(r.reportedMinutes) // 99.9 h = idle
    }

    @Test
    fun readingEtaAndFormat() {
        var r = Reading(model = "Elite 200 V2", soc = 50.0, acIn = 1100.0, dcIn = 0.0, acOut = 100.0, dcOut = 0.0)
        assertEquals(Eta.ToFull(62), r.eta())
        r = Reading(model = "Elite 200 V2", soc = 50.0, acIn = 0.0, dcIn = 0.0, acOut = 500.0, dcOut = 18.0)
        assertTrue(r.eta() is Eta.ToEmpty)
        assertEquals(Eta.Charged, Reading(model = "Elite 200 V2", soc = 100.0, acIn = 200.0, acOut = 200.0).eta())
        assertNull(Reading(model = "Elite 200 V2", soc = 60.0, acIn = 10.0, acOut = 0.0).eta())
        assertEquals("1 h 2 min", formatMinutes(62))
        assertEquals("45 min", formatMinutes(45))
        assertEquals("2 h", formatMinutes(120))
        assertEquals("—", formatPower(null))
        assertEquals("410 W", formatPower(410.0))
        r = Reading.fromValues("EL100V2", mapOf("time_remaining" to 3.0, "ac_input_voltage" to 121.3))
        assertEquals(180.0, r.reportedMinutes!!, 1e-9)
        assertEquals(121.3, r.gridVoltage!!, 1e-9)
    }

    @Test
    fun valueFormatting() {
        assertEquals("Inverter Output", enumText("INVERTER_OUTPUT"))
        assertEquals("Hours1", enumText("HOURS1"))
        assertEquals("on", formatValue(true))
        assertEquals("12.5", formatValue(12.5))
        assertEquals("3", formatValue(3.0))
        assertEquals("Silent", formatValue(Enums.ChargingMode.of(1)))
    }

    @Test
    fun frames() {
        assertEquals("0103006600016415", ReadCommand(102, 1).bytes.toHex(""))
        assertEquals("0103008c0007c5e3", ReadCommand(140, 7).bytes.toHex(""))
        assertEquals("010607dc00004944", WriteCommand(2012, 0).bytes.toHex(""))
        assertTrue(StationClient.isChallenge("2a2a0104a1b2c3d402ef".hexToBytes()))
        assertFalse(StationClient.isChallenge("2a2a0104a1b2c3d40000".hexToBytes()))
        assertFalse(StationClient.isChallenge("0103020057f9ba".hexToBytes()))
        assertEquals("0085", BluettiEncryption.hexsum(byteArrayOf(0x05, 0x80.toByte()) + ByteArray(128)).toHex(""))
        val response = "0007010203047dc57feb64a2f04b7390b3ae53c72153".hexToBytes()
        assertEquals(response.size, StationClient.encryptedFrameLength(response, secure = true))
        assertNull(StationClient.encryptedFrameLength(byteArrayOf(0), secure = false))
    }

    @Test
    fun modbusResponses() {
        val cmd = ReadCommand(102, 1)
        val ok = "0103020057f9ba".hexToBytes()
        assertTrue(cmd.isValidResponse(ok))
        assertEquals(87, cmd.parseResponse(ok).word(0))
        assertFalse(cmd.isValidResponse("0103020057f9bb".hexToBytes()))
        assertTrue(cmd.isExceptionResponse("01830201".hexToBytes()))
        assertEquals(5, cmd.expectedSize("0183".hexToBytes()))
    }

    @Test
    fun encryptedAdvertMarker() {
        assertEquals(true, encryptedFromAdvert(mapOf(0x4C42 to "UETTF12".toByteArray()))) // "BL" in the company id
        assertEquals(false, encryptedFromAdvert(mapOf(0x1234 to "BLUETTI123".toByteArray())))
        assertNull(encryptedFromAdvert(mapOf(0x1234 to byteArrayOf(1, 2))))
        assertNull(encryptedFromAdvert(emptyMap()))
    }

    @Test
    fun switchWrites() {
        val d = Devices.build("Elite 200 V2")!!
        val on = d.buildWriteCommand("ctrl_dc", true)!!
        assertEquals(2012, on.address)
        assertEquals(1, on.value)
        assertEquals(0, d.buildWriteCommand("ctrl_ac", false)!!.value)
        assertEquals(2, d.buildWriteCommand("ctrl_charging_mode", "TURBO")!!.value)
        assertNull(d.buildWriteCommand("total_battery_percent", 5))
    }

    @Test
    fun historyAveragesAndPersists() {
        val file = File.createTempFile("history", ".txt").apply { delete() }
        val h = History(file)
        val t0 = 1_700_000_000.0 - 1_700_000_000.0 % 60
        h.add(100.0, 50.0, 80.0, t0 + 1)
        h.add(300.0, 50.0, null, t0 + 30)
        h.add(10.0, 10.0, 81.0, t0 + 61) // next minute flushes the first
        assertEquals(3, h.series(600.0, t0 + 70).size)
        val day = h.series(86_400.0, t0 + 70)
        assertEquals(2, day.size)
        assertEquals(200.0, day[0].powerIn, 1e-9)
        assertEquals(80.0, day[0].soc!!, 1e-9)
        assertEquals(t0 + 30, day[0].t, 1e-9)
        h.save()
        // Loading trims to "now", so check the file round-trips via its lines instead.
        val lines = file.readLines()
        assertEquals("v1", lines[0])
        assertEquals(3, lines.count { it.startsWith("r,") })
        assertEquals(2, lines.count { it.startsWith("m,") })
        file.delete()
    }
}
