package dev.tersesquirrel.bluetti.protocol

/** One model's register map (bluetti-bt-lib's BluettiDevice). */
class DeviceProfile(
    val model: String,
    val iotVersion: Int,
    fields: List<DeviceField>,
    packFields: List<DeviceField> = emptyList(),
    val maxPacks: Int = 0,
) {
    val fields: List<DeviceField> = fields.sortedBy { it.address }
    val packFields: List<DeviceField> = packFields.sortedBy { it.address }

    val switchFields: List<DeviceField> get() = fields.filterIsInstance<SwitchField>()
    val selectFields: List<DeviceField> get() = fields.filterIsInstance<SelectField>()

    /** Parse a register payload read from [start]; fields not wholly inside it are skipped. */
    fun parse(start: Int, data: ByteArray, packNum: Int? = null): Map<String, Any?> {
        val words = data.size / 2
        val end = start + words // exclusive
        val parsed = LinkedHashMap<String, Any?>()
        for (f in fields + packFields) {
            if (f.address < start || f.address + f.size > end) continue
            val offset = 2 * (f.address - start)
            val value = f.parse(data.copyOfRange(offset, offset + 2 * f.size))
            if (!f.inRange(value)) continue
            val key = if (packNum != null && f in packFields) "pack_${packNum}_${f.name}" else f.name
            parsed[key] = value
        }
        return parsed
    }

    /** The write for a switch (Boolean) or select (EnumValue, name or Int) field, or null. */
    fun buildWriteCommand(name: String, value: Any): WriteCommand? {
        val field = fields.firstOrNull { it.name == name && it.writable } ?: return null
        val raw = when (field) {
            is SwitchField -> when (value) {
                is Boolean -> if (value) 1 else 0
                is Int -> value
                else -> return null
            }
            is SelectField -> when (value) {
                is EnumValue -> value.value
                is Int -> value
                is String -> field.enum.byName(value)?.value ?: return null
                else -> return null
            }
            else -> return null
        }
        return WriteCommand(field.address, raw)
    }

    fun copy(model: String) = DeviceProfile(model, iotVersion, fields, packFields, maxPacks)
}

/**
 * Model lookup on top of bluetti-bt-lib's register maps.
 *
 * The Elite 200 V2 is not in a bluetti-bt-lib release yet. A real unit
 * (encrypted BLE, BMS 41275) answers with the Elite 100 V2 register layout,
 * so that map is reused; writing the DC switch (2012) was confirmed on it.
 */
object Devices {
    private val nameRe = Regex(GeneratedDevices.NAME_PATTERN)
    private val extraNameRe = Regex("""^(PR200V2|E200V2|Elite\s200\sV2)(\d+)$""")
    private val extraModels = setOf("Elite 200 V2", "E200V2", "PR200V2")

    private val capacityWh = mapOf(
        "AC2A" to 204.0, "AC60" to 403.0, "AC60P" to 504.0, "AC70" to 768.0, "AC70P" to 864.0,
        "AC180" to 1152.0, "AC180P" to 1440.0, "AC200L" to 2048.0, "AC200M" to 2048.0,
        "AC200PL" to 2048.0, "AC300" to 3072.0, "AC500" to 5120.0, "EB3A" to 268.0,
        "EP500" to 5100.0, "EP500P" to 5100.0, "EL30V2" to 288.0, "PR30V2" to 288.0,
        "EL100V2" to 1024.0, "PR100V2" to 1024.0,
        "Elite 200 V2" to 2073.6, "E200V2" to 2073.6, "PR200V2" to 2073.6,
    )

    private val displayNames = mapOf(
        "EL30V2" to "Elite 30 V2", "PR30V2" to "Elite 30 V2",
        "EL100V2" to "Elite 100 V2", "PR100V2" to "Elite 100 V2",
        "E200V2" to "Elite 200 V2", "PR200V2" to "Elite 200 V2",
        "EL10" to "Elite 10",
    )

    val supportedModels: Set<String> get() = GeneratedDevices.all.keys + extraModels

    /** Model prefix from a BLE name such as ``Elite 200 V22439000498574``. */
    fun modelFromName(name: String?): String? {
        if (name.isNullOrEmpty()) return null
        for (re in listOf(nameRe, extraNameRe)) {
            val m = re.find(name) ?: continue
            val model = m.groupValues[1]
            if (model in GeneratedDevices.all || model in extraModels) return model
        }
        return null
    }

    fun build(model: String): DeviceProfile? {
        GeneratedDevices.all[model]?.let { return it() }
        if (model in extraModels) return GeneratedDevices.all.getValue("EL100V2")().copy(model)
        return null
    }

    fun displayName(model: String): String = displayNames[model] ?: model

    fun capacityWh(model: String): Double? = capacityWh[model]
}
