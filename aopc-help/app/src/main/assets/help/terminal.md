## The terminal this port ships with

The terminal is **Termux**, and every command in this guide is written for it. It is
pinned in the dock at the left of the taskbar, beside the browser and the store, and
it is in the app drawer under its own name.

Open it and you are in a shell **on the device itself** — the same machine the games
run on, not a remote one. There is nothing to install and no second system to log
into.

## Where the shell starts

Termux opens in its own home directory, and the prompt says so:

```
~ $
```

That is `/data/data/com.termux/files/home`. The programs Termux installs live in
`/data/data/com.termux/files/usr`, which the shell calls `$PREFIX`. Both are the app's
own files, so a wipe of the app's data takes the whole environment with it.

The shared storage is reachable without any setup: the port grants Termux the
permission to read it, so `/storage/emulated/0` is yours, and the folder this guide
uses for your own copies is `/storage/emulated/0/aopc`.

## Root: one tap in the manager

Most of what this guide asks for lives in files the system owns, and the system owns
them as root. Root on this port is **KernelSU**, and it is granted **per app**.

Open the KernelSU manager, find **Termux** in its list, and turn its root switch on.
That is the whole procedure. The grant is remembered across reboots, and it has to be
made again after the user data is wiped.

After that, `su` in Termux gives you a root shell, and one command
as root is written like this:

```
~ $ su 0 id
uid=0(root) gid=0(root) groups=0(root),3003(inet),... context=u:r:su:s0
```

**This port's `su` takes a uid and a command, not a flag.** `su -c '…'` is refused —
it answers `su: invalid uid/gid '-c'` — so the form that works is:

```
~ $ su 0 sh -c 'ls -l /data/aopc/identity'
```

The quotes matter: everything between them is the command that runs as root. Two
levels of quoting are a trap — when the inner command needs a quote of its own, use
the other kind.

The context in `id`'s answer is worth reading: `u:r:su:s0` is root,
`u:r:shell:s0` is the ordinary shell, and an app's own context is `u:r:app_…`. A
command that needs root says so, and every command in this guide that touches the
port's own files is written in the `su 0 sh -c` form.

## The everyday commands

These are the ordinary shell commands, and they work the way they do anywhere:

```
ls -la                  # list, with the hidden files
cd /storage/emulated/0  # change directory
cat file.txt            # print a file
mkdir -p a/b            # make a directory and its parents
cp -r from to           # copy, recursively
mv old new              # move or rename
rm file                 # delete
du -sh folder           # how big is it
df -h                   # how much room is left on each partition
free -h                 # how much memory is free
ps -A | grep game       # which processes are running
top -n 1                # one snapshot of the processor's work
grep -n text file       # find a line, with its number
head -20 file           # the first lines
tail -f file            # follow a file as it grows
wc -l file              # how many lines
sha256sum file          # the file's fingerprint
md5sum file             # the older fingerprint
```

The last two are the ones that matter most on this port. **A file that is copied is
not proved to be the file you copied** — compare the checksum before and after, every
time, because a silent no-op is the failure that costs hours.

## The system's own tools

Android's own commands are on the same PATH, and they answer about the running
system:

```
getprop                       # every property and its value
getprop ro.product.model      # one property
pm list packages              # what is installed
dumpsys activity top          # what is in the foreground
dumpsys window                # the windows and their sizes
settings get global airplane_mode_on
wm size                       # the screen's resolution
dumpsys SurfaceFlinger | head # the graphics stack
am start -n com.rovio.baba/com.rovio.baba.MainActivity
input keyevent KEYCODE_HOME
screencap -p /storage/emulated/0/aopc/screen.png
dmesg | tail -40              # the kernel's own log
logcat -d                     # the system's log (see the next article)
```

## Where to put your own files

Keep them in `/storage/emulated/0/aopc`. It is the one folder the port's own tools
read, the folder a file manager can open, and the folder the Game Manager exports
into. A file anywhere else is a file the system cannot reach and you cannot find
again.

## What not to do with a terminal

- **Do not write the port's own files while the port runs.** The identity table, the
  control map and the graphics configuration belong to the system, and the system
  rewrites them at every boot. Change the copies in your own folder and let the
  system's own tools install them.
- **Do not pull the disk out while the port is running.** Two writers on one
  partition is what breaks the saved keys, and the symptom is a boot that never gets
  past the start screen.
- **Do not delete anything under `/data/aopc`.** The port keeps its own state there,
  and the system's own files are the ones it cannot rebuild by itself.