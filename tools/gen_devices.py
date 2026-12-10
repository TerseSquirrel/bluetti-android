"""Generate Kotlin register maps from bluetti-bt-lib (run with the PC app's venv)."""
import enum, sys
from decimal import Decimal
from bluetti_bt_lib.devices import DEVICES, DEVICE_NAME_RE
from bluetti_bt_lib import fields as F

def num(x):
    if isinstance(x, Decimal) or isinstance(x, float):
        f = float(x)
        return repr(f)
    return f"{x}.0" if isinstance(x, int) else repr(x)

enums = {}
def enum_ref(e):
    enums[e.__name__] = e
    return f"Enums.{e.__name__}"

def opt(v):
    return "null" if v is None else num(v)

def field(f):
    n, a = f'"{f.name}"', f.address
    t = type(f)
    if t is F.SwitchField: return f"SwitchField({n}, {a})"
    if t is F.BoolField: return f"BoolField({n}, {a})"
    if t is F.BoolFieldNonZero: return f"BoolFieldNonZero({n}, {a})"
    if t is F.SelectField: return f"SelectField({n}, {a}, {enum_ref(f.e)})"
    if t is F.EnumField: return f"EnumField({n}, {a}, {enum_ref(f.e)})"
    if t is F.UIntField:
        return f"UIntField({n}, {a}, multiplier = {num(f.multiplier)}, min = {opt(f.min)}, max = {opt(f.max)})"
    if t is F.DecimalField:
        return (f"DecimalField({n}, {a}, scale = {f.scale}, multiplier = {num(f.multiplier)}, "
                f"min = {opt(f.min)}, max = {opt(f.max)})")
    if t is F.DecimalArrayField: return f"DecimalArrayField({n}, {a}, {f.size}, scale = {f.scale})"
    if t is F.StringField: return f"StringField({n}, {a}, {f.size})"
    if t is F.SwapStringField: return f"SwapStringField({n}, {a}, {f.size})"
    if t is F.SerialNumberField: return f"SerialNumberField({n}, {a})"
    if t is F.VersionField: return f"VersionField({n}, {a})"
    raise SystemExit(f"unknown field type {t}")

out = []
out.append("// GENERATED from bluetti-bt-lib 0.1.8 (MIT) by tools/gen_devices.py. Do not edit by hand.")
out.append("package dev.tersesquirrel.bluetti.protocol\n")
out.append("internal object GeneratedDevices {")
out.append('    const val NAME_PATTERN = """' + DEVICE_NAME_RE.pattern + '"""')
out.append("")
out.append("    val all: Map<String, () -> DeviceProfile> = mapOf(")
for name, cls in DEVICES.items():
    d = cls()
    fl = ",\n".join(f"                    {field(f)}" for f in d.fields)
    pk = ",\n".join(f"                    {field(f)}" for f in d.pack_fields)
    out.append(f'        "{name}" to {{')
    out.append(f"            DeviceProfile(")
    out.append(f'                model = "{name}",')
    out.append(f"                iotVersion = {d.get_iot_version()},")
    out.append(f"                fields = listOf(\n{fl},\n                ),")
    out.append(f"                packFields = listOf(\n{pk},\n                )," if d.pack_fields else "                packFields = emptyList(),")
    out.append(f"                maxPacks = {d.max_packs},")
    out.append(f"            )")
    out.append(f"        }},")
out.append("    )")
out.append("}\n")
out.append("object Enums {")
for name, e in sorted(enums.items()):
    members = ", ".join(f'{m.value} to "{m.name}"' for m in e)
    out.append(f'    val {name} = EnumDef("{name}", mapOf({members}))')
out.append("}")
print("\n".join(out))
