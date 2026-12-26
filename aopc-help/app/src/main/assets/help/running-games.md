## The games the port knows about

The port ships a per-game graphics configuration naming twelve games: Angry Birds 2, Shadow
Fight 2, Shadow Fight Arena, Candy Crush Saga, Among Us, Call of Duty: Mobile, Fortnite, Free
Fire Max, Brawl Stars, Critical Strike 2, Modern Ops and Mob Control. Each is told a mobile
GPU identity, so a title that branches on the vendor and renderer strings it gets back takes
the phone path instead of rendering magenta.

Naming a game is not the same as running it. The measured results differ per game, and they
are worth knowing before you spend an evening on one:

- **Candy Crush Saga** cold-launches to its first-run screen within about 90 seconds with no
  guest crash. One run in seven warm runs hit a sporadic SIGSEGV inside the translated game
  library. That crash is not explained by the graphics version, the shader cache or the app
  data, and it is recorded as unrooted.
- **Angry Birds 2** plays fullscreen at 1920x1080 on the current driver. It resumes in about
  four seconds, and reaches its tutorial at around the one-minute mark.
- **Bad Piggies** loads on the first try, alongside Candy Crush.
- **Modern Ops** resumes in about two seconds and its Unity player comes up.
- **Brawl Stars** dies at its own address inside its own library, a deliberate marker write by the game. It crashes the same way with and without the port's identity.
- **Free Fire Max** dies at a fixed address inside the translator. That is the translator's
  crash, not the game's, and it reproduces identically on older and newer drivers.
- **Fortnite** dies inside the translator too, on a divide-by-zero in the symbol lookup.
- **Call of Duty: Mobile** quits by its own hand. There is no crash and no tombstone.

## The freeform window trap

This one catches everybody. The AOPC desktop presents apps in a freeform window, the way a
desktop presents windows. A game that measures its own screen sees a different device in a
1612x907 freeform window than in a 1920x1080 fullscreen one.

So a game launched in a window is not a broken game, and a game measured in a window is not a
measurement. Launch fullscreen and immersive, always. The Game Manager's Fullscreen switch
defaults to fullscreen for exactly that reason, and the port's own launch helper sets both
the immersive policy and the fullscreen windowing mode.

## The ARM translation requirement

Most modern games are arm64-only APKs. On this x86_64 machine they run through IntelHoudini, the native bridge, which translates ARM64 guest code at run time. The decision is
made when the app is forked, from its own ABI. Installing an APK and launching it is allthat is needed; there is no daemon, no per-app switch and no extra configuration.

There is no 32-bit ARM path, so an armeabi-v7a-only game has no route on this machine.

An app that ships its own x86_64 libraries needs no translator at all. That is why some
vendors' apps install as native x86_64 and run directly.

## The anti-cheat situation

Call of Duty: Mobile carries ACE, Tencent's `libanogs.so`. ACE scans the process three ways
and, on finding an x86 host, writes the verdict `EmulatorType is UnknownX86` into the game's
own log. The game reads it and quits by its own hand.

Honest status:

- Two of the three scans are defeated. The modules scan no longer sees x86 code, because the
  translator's shim rewrites what the guest reads of its own maps. The properties scan is
  answered by the port's identity table.
- The third scan is the one left. It reads a word out of the process's own stack, so what it
  finds depends on the call history. That is why the verdict is **intermittent**. It can land
  at start-up, at about 50 seconds, at about two minutes, or at about six minutes.
- One run is not a measurement. Compare rates over several runs.
- The graphics identity lever is dead for this verdict. The decoded string table contains no
  vendor name, no renderer string and no graphics API name; what ACE reads is the memory map,
  the CPU information file and the brand strings. Do not spend a round on it.
- The **memory** a game reads is the tablet's — 12288 MB — not the machine's, and never more
  than the machine really has.

**One thing to know about the port's own answers.** The packer that ships with the game **renames the process** — the thread name and `argv[0]` alike — to the name of a system app, about a tenth of a second into its life, and it is not the same name twice. The port arms its kernel-side rules by command line, so a renamed process matches no rule: the port's hidden paths come back, the memory clamp stops, and the kernel's own name comes back with them. The framework's half still answers, because that arming happens at the fork. It is the kernel's half that goes quiet — and only for a process that has renamed itself.

There is a second wall as well. An app whose device list carries a mouse or a keyboard gets
the framework's null key-character map and dies on the first key. The port's fix keeps the
virtual keyboard visible and hides the rest, so the device list looks like a tablet's.

## Doing it from the terminal

The Game Manager is the better way to start a game, but the terminal can do the
same thing, and it is the way to **watch** one.

Full screen and immersive are two separate settings, and a game that measures its
own screen needs both:

```
settings put global policy_control immersive.full=*
am start --windowingMode 1 -n com.rovio.baba/com.rovio.abba.vkquality.VkQualityActivity
```

The activity is the game's own launcher activity. Ask the system which one it is:

```
cmd package resolve-activity --brief com.rovio.baba
```

and write the answer out in full — the package and the class — because the short
form is not something `am` can resolve.

To watch a game and keep its log, empty the log first, start the game, and dump
the log after it has had its minute:

```
logcat -c
am start --windowingMode 1 -n com.rovio.baba/com.rovio.abba.vkquality.VkQualityActivity
sleep 60
logcat -b all -d > /storage/emulated/0/aopc/logs/rovio.txt
```

The focused window is the signal, not the process list — a dying process is still
listed for a second or two:

```
dumpsys window | grep -i baba
```

And the game's own log is in the game's own folder, scrambled with a byte swap.
The games article has the path and the command that swaps it back.

## What to try when a game will not start

1. **Launch it fullscreen and immersive**, with the Game Manager or the port's launch
   helper. Rule out the freeform window before anything else.
2. **Watch it, don't guess.** The port's launch script launches a game fullscreen and
   immersive, watches it and keeps its log.
3. **Read the game's own log.** For Call of Duty it is XORed with `0x73`; the port's script
   decodes it and prints the verdict.
4. **Ask who killed it.** The port's crash reader reads the tombstones and says whether the
   game, the translator or the port's own tree was responsible. Each game dies at its own
   address and one game can have several of them, so the address decides nothing on its own.
5. **Clear state before you measure.** Clear the app's data and the shared shader cache, then
   wait at least a minute. A cold first launch can sit on a loading splash for a minute, and
   a warm cache turns a crash into a pass.
6. **Do not clear Call of Duty's data casually.** It carries about 12 GB of downloaded assets,
   and a clear means downloading them again. Use the no-clear option for a warm run.
7. **Check the focus, not the process list.** A dying process is still listed for a second or
   two. The focused window is the signal.
8. **If the screen is uniformly magenta, it is the shader, not the spoof.** Unity draws its
   default pink when a shader or a resource is missing. Check the GLSL version first, clear
   the app's data, then the translator blob, and only then the graphics driver.
9. **Do not force the OpenGL ES version upward.** A game that asked for 3.0 and is told 3.2
   may use features it does not have. One title refuses to start with "Your device does not
   match the hardware requirements of this application" when it is told 2.0, which is the
   proof that the per-game setting reaches the game.

> The graphics identity is a compatibility gate, not a performance lever. A five-way
> measurement of the identity strings changed nothing at all in the rendering path.
