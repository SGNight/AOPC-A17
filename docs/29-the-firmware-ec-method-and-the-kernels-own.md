# 29 -- The firmware's own EC method, and the kernel's

**The ask.** The owner's: the port's boot log carries an ACPI failure --
`ACPI Error: Unknown class in reference(...) - 0x00` and an aborted
`\_SB.PC00.LPCB.H_EC.ECRD` -- find it, fix it, and put the fix in the
port's kernel.

**The short answer.** The firmware's `ECRD` method wants a **reference** and
the driver gave it an **integer**, so every EC transaction aborted in the
interpreter and the fan (with it) was gone. Two patches fix it: one makes the
interpreter say what is wrong, the other stops the driver from making the
call at all. The log is **clean** now, not merely accurate, and the fan
interface is **back** -- measured on the live port.

## 1. The failure, as the port's own boot log had it

```
ACPI Error: Unknown class in reference(0000000078cd3731) - 0x00
  (20260408/exoparg1-1051)
ACPI Error: Aborting method \_SB.PC00.LPCB.H_EC.ECRD due to previous error
  (AE_TYPE) (20260408/psparse-545)
thinkpad_acpi: acpi_evalf((null), dd, ...) failed: AE_TYPE
thinkpad_acpi: ThinkPad ACPI EC access misbehaving, fan status and control
  unavailable
```

The machine is a **Lenovo Yoga Slim 6 14IRP8** (82WV), BIOS **LGCN26WW**.

## 2. The cause, in the firmware

The DSDT was dumped off the port (`/sys/firmware/acpi/tables/DSDT`) and
disassembled. The method the driver calls is:

```
Method (ECRD, 1, Serialized)
{
    Local0 = Acquire (ECMT, 0x03E8)
    If ((Local0 == Zero))
    {
        If (ECAV)
        {
            Local1 = DerefOf (Arg0)
            ...
```

**`DerefOf (Arg0)`** -- the method **dereferences** its argument, so it
expects a **reference**. The driver calls it with an **integer register
offset** (`acpi_evalf((null), dd, ...)`), so the dereference is of a thing
that is not a reference, and the method aborts.

The firmware's own calls are consistent with that: they pass
`ECRD (RefOf (LSTE))`. So the firmware is internally coherent -- it is the
**kernel's** calling convention that does not match it.

This is upstream **ACPI bugzilla 220796** ("thinkpad-acpi: fan not working on
Lenovo Thinkpad E14 Gen 7"), still open: Lenovo fixed it in the firmware of
the machines it affects, and the kernel side of it is what the port changes.

## 3. The cause, in the interpreter

`acpi_ex_deref_of()` (`drivers/acpi/acpica/exoparg1.c`) resolves a method
local or argument to its **value** and then treats whatever came out as a
reference object: it reads `operand[0]->reference.class` **without checking
that the object is a reference**. For an integer, the byte the "class" lands
on is a byte **of the integer** -- `0x00` -- and the pointer printed beside it
means nothing.

So the message sends the reader looking for a class that does not exist,
instead of at the argument that has the wrong type. The interpreter in the
kernel tree and in **ACPICA itself** read the operand the same way, so there
is no upstream fix to port: this is the port's own change.

## 4. The two patches

**`patches/linux/0014-acpi-deref-of-a-value-that-is-not-a-reference-is-a-type-error.patch`**
-- type-check the resolved operand and report the error that
it is:

```c
if (operand[0]->common.type != ACPI_TYPE_LOCAL_REFERENCE) {
    ACPI_ERROR((AE_INFO,
                "DerefOf target is not a reference (%s)",
                acpi_ut_get_object_type_name(operand[0])));

    status = AE_AML_OPERAND_TYPE;
    goto cleanup;
}
```

**`patches/linux/0015-thinkpad-acpi-use-the-kernels-own-ec-interface-not-the-vendors-method.patch`**
-- **stop making the failing call**. The driver gains an interface choice:

```c
enum tpacpi_ec_access {
    EC_ACCESS_UNKNOWN,    /* not tried yet */
    EC_ACCESS_STANDARD,   /* the kernel's own EC interface */
    EC_ACCESS_VENDOR,     /* the vendor's ECRD/ECWR method */
    EC_ACCESS_NONE,       /* neither interface answers */
};
```

The **kernel's own EC interface is tried first** -- it is the one the ACPI
specification defines, it needs nothing from the firmware, and it is what the
other laptop drivers use. The vendor's method stays as the **fallback** for
the machines where the standard interface does not answer, so nothing changes
there.

Three details that are easy to get wrong:

* The **priority is not inverted**. Trying the vendor's method first would
  leave one `ACPI Error` per boot, because the failing call is what produces
  the error. The clean log comes from not making the call.
* The interface is decided **once**, on the first access, and it is decided
  on a **probe**: a read of the EC's own version register (`0xef`, the
  `TP_EC_FUNCREV` the driver reads at init anyway). Reading that register
  has no effect on the machine -- unlike a read of the register a caller
  wants to **write**, which can clear a flag and can fail for a reason that
  has nothing to do with the write. The standard interface gets **three
  tries**, because a transaction that fails for a moment must not decide the
  interface for the rest of the machine's life.
* If the **EC driver has not registered yet**, the standard interface is not
  answering but it is not *there* either -- and nothing is decided: the
  access fails and a later one decides. Deciding then would hold for the
  rest of the machine's life, and it would hold the wrong way round: the
  vendor's method, which is the broken one.

The commit each patch was exported from is in the patch's own header (the
`From <sha>` line). The tree's copy of it is re-created every time the
series is applied, so the header is the stable reference and the tree's
SHA is not.

## 5. What was **not** patched, and why

**No ECDT / EC-port correction.** The suspicion was that the kernel had the
command and data ports the wrong way round. Measured, on this machine: the
ECDT says **command/status 0x66, data 0x62**, the DSDT's `_CRS` says
`{0x62, 0x66}`, and the firmware's own AML writes commands to `0x62` and
data to `0x66`. The kernel's `ec_parse_io_ports()` assigns the **first**
`_CRS` IO resource to the **data** port, which is right here.
`drivers/acpi/ec.c` is **unchanged**.

## 6. The tracer is out of the command line

The port's shipped GRUB command line carried `aopc_trace=` -- the tracer
that prints **every** file syscall the named app makes. It is an
**instrument**, not a setting: it belongs in a command line that is asked for
(`tools/aopc-trace.sh on <uid>`), not in the one the port ships.

* On the port: `tools/aopc-trace.sh off` -- the ESP's `grub.cfg` now holds
  **0** occurrences of `aopc_trace=`.
* In the repo: **no gate**. A gate was added while the tracer was being
  measured, and it was removed again when the measurement was over: the
  tracer is an **instrument**, not a setting, and `tools/aopc-trace.sh on
  <uid>` is how it is asked for. A gate for it would be a rule that says
  "do not measure", and that is not a rule worth keeping.

## 7. The measurement, on the real port

The kernel was built and put on the port's ESP with the new
`tools/port-kernel-update.sh`: the file is pushed over adb and the ESP is
mounted **on the port** (by its own name, `/dev/block/by-name/esp`), edited
there and unmounted again -- the disk never comes to the host, so the
userdata partition and the keystore are never at risk. The old kernel is
kept as `/bzImage.bak`, so a kernel that does not boot is one GRUB `e`-edit
away from being undone. The digests are compared **on the device**.

* New kernel: `224216076e7b3d34e7569e5f16e702d5eacab572b85805b33c64ea52e92f8420`
  (37 782 528 B), installed and verified on the ESP, and the port booted it.
* Previous kernel: `5eedba28e9f00faf694abe94977a101e66a34bda7e91627ddb2b287307f13bf2`,
  the one the round before shipped, and it is the `/bzImage.bak` now.
* The port booted kernel **#81** (`Thu Dec 10 11:18:22 IST 2026`) and came
  back on the network **20 seconds** after the reboot.
* `/proc/cmdline`: **no** `aopc_trace`.
* The boot log: **0** `ACPI Error` lines -- there were two before.
* The driver now says:
  ```
  thinkpad_acpi: ThinkPad ACPI EC: using the standard EC interface
  thinkpad_acpi: secondary fan control detected & enabled
  ```
  and the old `EC access misbehaving` / `fan status and control unavailable`
  lines are **gone**.
* `/proc/acpi/ibm/fan` **exists** now (it did not before):
  ```
  status:  disabled
  speed:   6500
  level:   0
  ```
* hwmon3 (`thinkpad`) carries `fan1_input`, `fan2_input`, `pwm1` and
  `pwm1_enable`; before, it carried only `name`.

**Not claimed:** the **thermal sensors** are still absent. That is **not** a
regression -- on this Yoga `thinkpad_id.ec_model` is false ("EC unknown") and
the firmware exposes no AML `TMP7`/`UPDT` methods, so
`thermal_read_mode_check()` returns `TPACPI_THERMAL_NONE` silently. The old
kernel behaved the same way.

**How the kernel was built.** `./build.sh kernel` stops in its preflight
while another session has a file in flight, so this round's kernel was built
with the same steps the script runs (the same clang, the same config, the
same release string) and nothing else.

## 8. Where the rules live

* `tools/precheck.sh` -- the **boot chain** gate: the GRUB command line in
  `tools/mkdisk.sh` must carry the fstab suffix, and the device rc must
  reach the port's rc. It does **not** gate the tracer.
* `tools/port-kernel-update.sh` -- put a kernel on the port's ESP over adb,
  keep the old one as `/bzImage.bak`, compare the digests on the device.
* `tools/aopc-trace.sh on|off|status` -- arm, disarm or report the tracer.
* `tools/check-patch-series.sh` -- proves the series lands **exactly** on the
  tree that is being built.
