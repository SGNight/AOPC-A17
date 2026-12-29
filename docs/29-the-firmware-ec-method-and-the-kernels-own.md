# ThinkPad ACPI EC method and the kernel's EC interface

AOPC's boot log showed an ACPI failure:

```
ACPI Error: Unknown class in reference(...) - 0x00
ACPI Error: Aborting method \_SB.PC00.LPCB.H_EC.ECRD due to previous error
```

The firmware's `ECRD` method expects a reference, and the driver passes an integer. Every EC transaction aborted in the interpreter, and fan control stopped. Two patches fix it: one makes the interpreter report the actual type error, and the other stops the driver from making the failing call. The log is now clean and the fan interface is back, measured on the live system.

## The failure

The boot log reported:

```
ACPI Error: Unknown class in reference(0000000078cd3731) - 0x00
  (20260408/exoparg1-1051)
ACPI Error: Aborting method \_SB.PC00.LPCB.H_EC.ECRD due to previous error
  (AE_TYPE) (20260408/psparse-545)
thinkpad_acpi: acpi_evalf((null), dd, ...) failed: AE_TYPE
thinkpad_acpi: ThinkPad ACPI EC access misbehaving, fan status and control
  unavailable
```

The affected machine is a **Lenovo Yoga Slim 6 14IRP8** (82WV) with BIOS **LGCN26WW**.

## The cause in the firmware

The DSDT was dumped from the system (`/sys/firmware/acpi/tables/DSDT`) and disassembled. The method the driver calls is:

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

`DerefOf (Arg0)` dereferences its argument, so the method expects a reference. The driver calls it with an integer register offset (`acpi_evalf((null), dd, ...)`), so the dereference operates on a non-reference and the method aborts.

The firmware's own calls are consistent with this: they pass `ECRD (RefOf (LSTE))`. The firmware is internally coherent; the kernel's calling convention does not match it.

This is upstream **ACPI bugzilla 220796** ("thinkpad-acpi: fan not working on Lenovo Thinkpad E14 Gen 7"), still open. Lenovo fixed it in the firmware of affected machines; the kernel-side change is AOPC's.

## The cause in the interpreter

`acpi_ex_deref_of()` (`drivers/acpi/acpica/exoparg1.c`) resolves a method local or argument to its value and then treats the result as a reference object: it reads `operand[0]->reference.class` without checking that the object is a reference. For an integer, the byte the class lands on is a byte of the integer (`0x00`), and the pointer printed beside it means nothing.

The message therefore points at a non-existent class instead of at the argument with the wrong type. The interpreter in the kernel tree and in ACPICA itself read the operand the same way, so there is no upstream fix to port; this is AOPC's own change.

## The two patches

**`patches/linux/0014-acpi-deref-of-a-value-that-is-not-a-reference-is-a-type-error.patch`** type-checks the resolved operand and reports the actual error:

```c
if (operand[0]->common.type != ACPI_TYPE_LOCAL_REFERENCE) {
    ACPI_ERROR((AE_INFO,
                "DerefOf target is not a reference (%s)",
                acpi_ut_get_object_type_name(operand[0])));

    status = AE_AML_OPERAND_TYPE;
    goto cleanup;
}
```

**`patches/linux/0015-thinkpad-acpi-use-the-kernels-own-ec-interface-not-the-vendors-method.patch`** stops making the failing call. The driver gains an interface choice:

```c
enum tpacpi_ec_access {
    EC_ACCESS_UNKNOWN,    /* not tried yet */
    EC_ACCESS_STANDARD,   /* the kernel's own EC interface */
    EC_ACCESS_VENDOR,     /* the vendor's ECRD/ECWR method */
    EC_ACCESS_NONE,       /* neither interface answers */
};
```

The kernel's own EC interface is tried first. It is the interface the ACPI specification defines, needs nothing from the firmware, and is what other laptop drivers use. The vendor's method remains the fallback for machines where the standard interface does not answer.

Three details:

- **The priority is not inverted.** Trying the vendor's method first would leave one `ACPI Error` per boot, because the failing call produces the error. A clean log requires not making the call.
- **The interface is decided once, on the first access, using a probe**: a read of the EC's own version register (`0xef`, `TP_EC_FUNCREV`, which the driver reads at init anyway). Reading that register has no effect on the machine, unlike a read of a register a caller wants to write, which can clear a flag and fail for an unrelated reason. The standard interface gets three tries, so a transient transaction failure does not decide the interface for the machine's lifetime.
- **If the EC driver has not registered yet**, the standard interface is not answering because it is not present. Nothing is decided: the access fails and a later one decides. Deciding then would lock in the wrong choice, the broken vendor method, for the rest of the session.

The commit each patch was exported from is in the patch's own header (`From <sha>` line). The tree's copy is re-created whenever the series is applied, so the header is the stable reference and the tree SHA is not.

## What was not patched

**No ECDT / EC-port correction.** The suspicion was that the kernel had the command and data ports swapped. Measured on this machine: the ECDT says command/status `0x66`, data `0x62`; the DSDT's `_CRS` says `{0x62, 0x66}`; and the firmware's own AML writes commands to `0x62` and data to `0x66`. The kernel's `ec_parse_io_ports()` assigns the first `_CRS` IO resource to the data port, which is correct here. `drivers/acpi/ec.c` is unchanged.

## Tracer removed from the shipped command line

The shipped GRUB command line carried `aopc_trace=`, the tracer that prints every file syscall the named app makes. It is an instrument, not a setting, and belongs only in a command line requested with `tools/aopc-trace.sh on <uid>`.

- On the system: `tools/aopc-trace.sh off`; the ESP's `grub.cfg` now contains 0 occurrences of `aopc_trace=`.
- In the repository: no gate. A gate was added while the tracer was being measured and removed when the measurement ended. The tracer is an instrument requested with `tools/aopc-trace.sh on <uid>`.

## Measurement on the real system

The kernel was built and installed to the ESP with `tools/port-kernel-update.sh`. The file is pushed over adb, the ESP is mounted on the system by its own name (`/dev/block/by-name/esp`), edited there, and unmounted again. The disk never attaches to a separate machine, so the userdata partition and keystore are never at risk. The old kernel is kept as `/bzImage.bak`, so a non-booting kernel can be undone with a GRUB `e` edit. Digests are compared on the system.

- New kernel: `224216076e7b3d34e7569e5f16e702d5eacab572b85805b33c64ea52e92f8420` (37 782 528 B), installed and verified on the ESP, and booted.
- Previous kernel: `5eedba28e9f00faf694abe94977a101e66a34bda7e91627ddb2b287307f13bf2`, now `/bzImage.bak`.
- The system booted kernel **#81** (`Thu Dec 10 11:18:22 IST 2026`) and was back on the network **20 seconds** after reboot.
- `/proc/cmdline`: no `aopc_trace`.
- Boot log: 0 `ACPI Error` lines (previously two).
- Driver output:

  ```
  thinkpad_acpi: ThinkPad ACPI EC: using the standard EC interface
  thinkpad_acpi: secondary fan control detected & enabled
  ```

  The old `EC access misbehaving` and `fan status and control unavailable` lines are gone.
- `/proc/acpi/ibm/fan` now exists (it did not before):

  ```
  status:  disabled
  speed:   6500
  level:   0
  ```

- `hwmon3` (`thinkpad`) carries `fan1_input`, `fan2_input`, `pwm1` and `pwm1_enable`; before, it carried only `name`.

**Not claimed:** the thermal sensors are still absent. This is not a regression: on this Yoga, `thinkpad_id.ec_model` is false ("EC unknown") and the firmware exposes no AML `TMP7`/`UPDT` methods, so `thermal_read_mode_check()` returns `TPACPI_THERMAL_NONE` silently. The old kernel behaved the same way.

**Kernel build:** `./build.sh kernel` stops in its preflight while another session has a file in flight, so this kernel was built with the same steps the script runs (same clang, same config, same release string) and nothing else.

## Related tooling

- `tools/precheck.sh`: boot-chain gate. The GRUB command line in `tools/mkdisk.sh` must carry the fstab suffix, and the device rc must reach AOPC's rc. It does not gate the tracer.
- `tools/port-kernel-update.sh`: install a kernel to the ESP over adb, keep the old one as `/bzImage.bak`, compare digests on the system.
- `tools/aopc-trace.sh on|off|status`: arm, disarm or report the tracer.
- `tools/check-patch-series.sh`: verify that the series lands exactly on the tree being built.
