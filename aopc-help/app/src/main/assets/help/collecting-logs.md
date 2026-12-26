## Two ways to get logs

There are two routes, and which one you use is decided by a single question:
**is the port answering?**

- **The live route** — the port is up and you can reach it over the network. Fast,
  and it gives you everything.
- **The disk route** — the port is stuck, has no network, or the wireless debugging
  port does not answer. You move the port's own disk to the build machine and read
  what the boot wrote there. It takes minutes, and the port has to be **off** while
  you do it.

When the port is answering, the **terminal** is the quickest way in: open Termux,
and the system's own log is one command away. The terminal articles have the
commands; this article is about what is where.

## The files the system already writes for you

You do not have to set anything up. The port collects its own logs on every boot and
writes them to its own disk, as plain text:

```
/data/local/tmp/bootlog.txt      the system log
/data/local/tmp/kmsg.txt         the hardware inventory, and the kernel log
/data/local/tmp/props.txt        the graphics state and the properties it read
/data/vendor/pc/pstore.txt       the kernel panic of the last boot
```

> The kernel's own messages are closed to the shell by default, so the file named
> `kmsg.txt` carries the **inventory of the hardware** — every device with the
> driver it is bound to — and says at its end that the kernel log itself was out of
> reach. The kernel's own log is read with `dmesg` as root, and the system log is
> the one that has the framework's words in it.

The kernel log and the system log each have a copy of the **previous boot** beside
them — `bootlog.prev.txt` and `kmsg.prev.txt` — so a boot that fails and the reboot
that follows it do not erase each other.

**Read the kernel log and the system log together.** The system's own messages are
split across the two: the early ones go to the kernel, and the later ones go to the
system log once the log daemon is up. A single message is often half in one file and
half in the other.

From a root shell in Termux:

```
su 0 sh -c 'tail -100 /data/local/tmp/bootlog.txt'
su 0 sh -c 'grep -iE "Fatal signal|FATAL EXCEPTION" /data/local/tmp/bootlog.txt'
su 0 sh -c 'cat /data/vendor/pc/pstore.txt'
```

## The live route

The port is reached over the network on port 33445, and the address it answers on is
not fixed. The helper scripts find it for you; use them rather than a hard-coded
address, because a stale address does not fail quickly — it hangs.

Two traps, both measured:

- **Connecting to an address that is no longer there hangs** instead of failing. The
  helper scripts put a short timeout on every attempt.
- **A stale device list makes every push go to no device at all**, and prints no
  error. The device keeps the old file, and the measurement you take is of the old
  build. The rule that follows: after anything that replaces a file on the device,
  compare the checksums before and after.

When you pull the log, use the port's own capture script. A plain redirect-to-file
loses exactly the part that matters — the crash, the spinning process, the last
words before the machine spins — because the output is buffered and only flushed at
the end.

From the terminal on the device itself there is no buffering to fight: `logcat` writes
as it goes, and the file you make with it is complete when the command returns. The
terminal article has the commands, including how to narrow the log to one app and how
to `grep` it for the thing you are looking for.

## The disk route

The port's disk is a normal disk with a partition layout. The command finds the right
partition by its label, mounts it **read-only** — nothing is written to it — copies
the logs out, and prints a summary of the boot: which graphics driver bound, whether
the firmware loaded, and which graphics implementation each part of the system chose.

**Move the disk with the port switched off.** Two things go wrong if you do not:

- If the disk is open on the build machine while the port is running, the two of them
  write to the same place and the port's saved keys are damaged. The symptom is a
  boot that never gets past the start screen.
- Pulling the disk out while the port is running panics the kernel, with no trace of
  it in the system's own log.

Your desktop may mount the partition by itself as soon as you plug the disk in — that
is the most common way this mistake happens without anybody typing anything. The
port's own helper has three commands for it: one to attach the disk (and it **refuses**
while the port is answering), one to release it again (unmounting everything,
including the partition the desktop mounted by itself), and one that only reports
whether you are safe to go ahead.

## When the port never comes up

Three failures look the same from the outside — the machine sits at the start screen
— and the log tells them apart.

**One is the system process dying.** The log repeats a fatal error in the system
process, and the port has no network and no wireless debugging port at all: it has
simply vanished. The cause is in the log, in the line above the fatal error, and it
is about the system refusing its own components.

**The other is the keystore.** The log says the saved key cannot be decrypted, with
an error code of minus 33. This one cannot be repaired while the system is running:
the repair needs the old key to unwrap, and there is no old key left. The fix is
done with the port switched off and the disk detached, by a script that refuses to
run while the partition is mounted.

**The third is a file that was replaced under a running system.** When the system's
own code is swapped while the port is running, the running copy can be left reading
a file that is being rewritten, and the system process dies in a loop — the screen
goes back to the start message again and again. The log shows the same fatal error
over and over, and the fix is the opposite of what it looks like: the change has to
be made with the port **down**.

**Do not go looking for the keystore first.** A boot that never gets past the start
screen is usually something else, and the log says which.

For comparison, a healthy boot has zero "read barrier state mismatch" errors and zero
aborts of the system's process. The failing boot had seven and five or more.

## What to send when something is wrong

Not a file path — a path on the build machine is not a thing anybody else can open.
**The command and what it printed.**

The minimum useful set is the kernel log and the system log from one boot, plus the
panic record if the kernel panicked, plus the crash's own record if a process died.
One screen of the right lines beats a megabyte of the wrong ones, and `grep` is how
you turn a million lines into the right ones.

The port also ships readers that turn a log into an answer: one that says which
graphics driver bound and whether the boot was healthy, one that reads the game's own
log and prints the anti-cheat's verdict, and one that reads the crash records and
says what killed each game.