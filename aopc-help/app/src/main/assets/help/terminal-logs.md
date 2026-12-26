## Two kinds of log

The system writes its log in two places, and they are not the same thing.

- **The live log** is `logcat`, a ring buffer in memory. It is fast to read and it
  is gone at the next reboot. It is also the only place the running system's own
  words are.
- **The kept log** is what the port writes to its own disk on every boot: the kernel
  log, the system log and the panic record. It survives a reboot and a crash, and it
  is what you read when the port will not answer at all.

For a problem you can see, read the live log. For a port that will not come up, read
the kept log — the next article lists where it is.

## Reading the live log

`logcat` prints the log as it happens. Press `Ctrl` and `C` together to stop it, or
add `-d` to dump what is there and come back to the prompt at once:

```
logcat -d                          # everything, and back to the prompt
logcat -d -b crash                 # only the crashes
logcat -d -b system                # only the system's own messages
logcat -d -b all -v threadtime     # every buffer, with the thread's name
```

The `-b` names are the buffers: `main` is the default, `system` is the system's own,
`crash` is where a fatal exception and a native crash are copied, `events` is the
binary events, and `radio` is the radio, which this port does not have.

**Start from an empty log.** The buffer holds what came before, and the line you are
looking for may be an hour old:

```
logcat -c
```

Then do the thing that goes wrong, and dump the log. A capture that starts before the
reproduction is worth ten captures that start after it.

## One app only

The whole log of a game is mostly other apps. `--pid` narrows it to one process:

```
logcat -d --pid=$(pidof com.rovio.baba)
```

If the app is not running, `pidof` answers nothing and the command waits for the log
with nothing to show — that is what an empty log is, not a broken command.

## Saving it before it rolls

The buffer is a ring: it is overwritten. Write it to your own folder as soon as you
have the reproduction:

```
mkdir -p /storage/emulated/0/aopc/logs
logcat -b all -d -v threadtime > /storage/emulated/0/aopc/logs/logcat.txt
dmesg > /storage/emulated/0/aopc/logs/kmsg.txt
```

The kernel's own log is worth taking at the same time: the early messages — the
graphics driver's choice, the memory, the translator's registration — are in the
kernel log and not in `logcat` at all.

> The kernel's ring buffer is closed to the shell by default, so `dmesg` wants root.
> The file the port keeps at `/data/local/tmp/kmsg.txt` answers the hardware
> questions instead — it carries the inventory of every device with the driver it
> is bound to — and it says at its end that the kernel's own log was out of reach.
> Both are worth having.

## Finding the line you want

A log is a million lines and one of them is the answer. `grep` is the tool, and these
are the searches that come up most often:

```
# the translator: the guest's own code and the port's shim
logcat -b all -d | grep -i houdini

# the port's own lines: the identity, the path policy, the control daemon
logcat -b all -d | grep -i 'aopc'

# a native crash
logcat -b all -d | grep -n 'Fatal signal'

# a Java crash
logcat -b all -d | grep -n 'FATAL EXCEPTION'

# the graphics stack: Mesa, the driver, the display
logcat -b all -d | grep -iE 'MESA-EGL|mesa:|drm|i915|amdgpu|nouveau'

# the adb channel
logcat -b all -d | grep -i adbd

# the package manager and the installer
logcat -b all -d | grep -iE 'PackageManager|PackageInstaller'

# the keyboard and the mouse: the dispatcher
logcat -b all -d | grep -iE 'InputDispatcher|inputflinger'
```

Add `-i` for a case-insensitive search, `-n` for the line numbers, and `-v` for the
lines that do **not** match — `grep -v` is how you take the noise away:

```
# everything about the translator EXCEPT the noise
logcat -b all -d | grep -i houdini | grep -v 'MESA-EGL'

# the errors only
logcat -b all -d '*:E'
```

The last one is worth knowing: `logcat '*:E'` shows the error level and above, and on
a busy system it is a page instead of a wall.

## The crash records: the tombstones

A native crash — a segfault in a native library — leaves a **tombstone**: a file with
the whole story of the crash, the threads, the libraries and the register values.
They are on the disk, one file per crash:

```
su 0 sh -c 'ls -1t /data/tombstones/'
su 0 sh -c 'cat /data/tombstones/tombstone_30'
```

Read the **first** frame of the backtrace. That frame is the library that died, and
it is what names the owner of the crash: a frame in the game's own library is the
game's, a frame in the translator is the translator's, and a frame in the system's
own library is the port's.

Two things to know about them:

- **A crash inside a translated app often leaves no tombstone.** The crash helper
  itself fails, and the record is only in the log. So "no tombstone" is not "no
  crash" — read the log's `Fatal signal` lines too.
- **The tombstones are not the framework's crash history.** That is the dropbox, and
  it is listed below.

## The framework's own crash records

The system keeps a record of every crash of every system process, with the stack
inside:

```
su 0 sh -c 'ls -1t /data/system/dropbox/ | head'
su 0 sh -c 'dumpsys dropbox --print | head -60'
```

The names are what to look for: `system_server_crash` is the system process, and
`data_app_crash` is an app. The count of these records is a number worth comparing
before and after a change — that is how a fix is proved.

## The logs the port keeps for you

The port writes these itself, on every boot, with no setup:

```
/data/local/tmp/bootlog.txt     # the system log
/data/local/tmp/kmsg.txt        # the kernel log
/data/local/tmp/props.txt       # the graphics state and the properties it read
/data/vendor/pc/pstore.txt      # the kernel panic of the last boot
```

Each of the first two has the previous boot beside it — `bootlog.prev.txt` and
`kmsg.prev.txt` — so a boot that fails and a reboot that succeeds do not erase each
other.

To read them:

```
su 0 sh -c 'tail -50 /data/local/tmp/bootlog.txt'
su 0 sh -c 'grep -iE "Fatal signal|FATAL EXCEPTION" /data/local/tmp/bootlog.txt'
su 0 sh -c 'cat /data/vendor/pc/pstore.txt'
```

The panic record is also in the kernel's own store, before the port copies it out:

```
su 0 sh -c 'ls -l /sys/fs/pstore/'
```

## What to send when something is wrong

Not a path. **A path on your device is not a thing anybody else can open.** Send the
command and what it printed.

The minimum useful set is one boot's kernel log and system log, the panic record if
there is one, and the crash's own record — the tombstone or the `Fatal signal` lines.
One screen of the right lines beats a megabyte of the wrong ones, and `grep` is how
you turn a million lines into the right ones.