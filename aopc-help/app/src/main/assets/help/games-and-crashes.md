## A game that closes is not always a crash

This port translates ARM64 game code while it runs. A game that dies here
usually has not crashed: it has read something about the machine, decided it
is not what it expected, and closed itself.

That is worth knowing before you spend an evening on one, because the fix
for "the game is broken" is often nothing you can do in the settings.

## Which crash belongs to whom

- **Call of Duty: Mobile** closes by itself after reading the anti-cheat's
  verdict. There is no crash record at all, because it never crashed.
- **Clash of Clans** and **Brawl Stars** die at an address the publisher's
  own protection writes on purpose. There is no crash record either, because
  the protection holds the process while it does it.
- **Angry Birds 2** dies at an address the game wrote on purpose.
- **Fortnite** dies inside the translation layer itself, on a division by
  zero while looking up a symbol. That one is the translator's, not the
  game's.
- **Candy Crush Saga** sometimes spins in a crash loop inside its own code.
  It happens in about one warm run out of seven, and nobody has found the
  cause yet.

So a game can have **three different walls**, and each one needs a different
answer. The crash records the port reads say which is which, by the address
and by the frame the crash stopped in.

## Reading the crash record yourself

A native crash leaves a **tombstone** on the disk, one file per crash, and the
first frame of its backtrace names the owner of the crash:

```
su 0 sh -c 'ls -1t /data/tombstones/ | head'
su 0 sh -c 'cat /data/tombstones/tombstone_30 | head -40'
```

A frame in the game's own library is the game's, a frame in the translator is
the translator's, and a frame in the system's own library is the port's.

And the log has the crash even when there is no tombstone, which is what
happens to a crash inside a translated app:

```
logcat -b crash -d | grep -n 'Fatal signal'
logcat -b all -d | grep -n -A 20 'Fatal signal'
```

The framework's own crash history — the system process, and the apps — is a
separate record, in the dropbox:

```
su 0 sh -c 'ls -1t /data/system/dropbox/ | head'
su 0 sh -c 'dumpsys dropbox --print | head -60'
```

## Where the verdict actually is

**It is not in the system log.** The anti-cheat's answer is in the game's
own log file, inside the game's own folder, and that file is scrambled with a
simple byte swap — the port's own tool reads it and prints the verdict in
plain text.

The game's own log is here, for a game that writes one:

```
/storage/emulated/0/Android/data/<package>/cache/Cache/Log/codm_<date>.log
```

Every byte of it is swapped with the same value, `0x73`, so it reads as noise
until it is swapped back. The anti-cheat's own two files sit beside it and are
**not** scrambled:

```
/storage/emulated/0/Android/data/<package>/files/log.log
/storage/emulated/0/Android/data/<package>/files/anti_log.log
```

To read the game's own log in the terminal, swap the bytes back. With Python
installed in Termux (`pkg install python`):

```
python3 -c "import sys;d=open(sys.argv[1],'rb').read();sys.stdout.buffer.write(bytes(b^0x73 for b in d))" /storage/emulated/0/Android/data/com.activision.callofduty.shooter/cache/Cache/Log/codm_20261224.log | grep -i 'EmulatorType'
```

The same file can be pulled to a PC and read with the port's own reader, which
prints the verdict in plain text.

There are three answers, and they mean different things:

- **A verdict naming an emulator.** The anti-cheat decided this is an
  emulator.
- **No verdict in the log.** The log has no answer in it. That is **not** the
  same as "it decided this is a real device".
- **No log at all.** The game never wrote one. That is a different fact
  again, and it is worth knowing: a missing log is not a clean log.

## The verdict is intermittent

**One run tells you nothing.** On the measured rounds, the game failed in
seven runs out of eleven. The verdict can arrive at start-up, or half a
minute in, or after two minutes, or after six.

That is why the port measures this as a **rate** rather than as a verdict:
run it several times, count the failures, and compare the rate before and
after a change. A single "it worked today" is worth nothing.

Two of the anti-cheat's three checks are already defeated — the one that
looks for foreign code in the process's own memory, and the one that reads
the system properties. The third one reads a value out of the process's own
stack, so what it finds depends on what the process has been doing. That is
exactly why the answer is intermittent.

## Launch it full screen

**A game in a window is not a broken game, and a game measured in a window is
not a measurement.** The desktop presents apps in a freeform window, and a
game that measures its own screen sees a different device in a window than
it does full screen.

The Games Manager's full screen switch is on by default for that reason, and
the port's own launch helper sets both the full screen and the immersive
mode before the game starts.

## Only 64-bit ARM games will run

The translation layer handles 64-bit ARM only. A game that ships **only**
32-bit ARM code has no way to run here, and the install refuses it with a
message about no matching processor architecture.

An app that ships its own x86_64 libraries needs no translation at all, which
is why some apps install as native and just run.

## What has already been tried and ruled out

Each of these was measured, not guessed:

- **Changing the graphics identity** — the anti-cheat does not read the
  graphics strings at all. It reads the memory map, the processor
  information and the brand strings. Moving the graphics ids changes
  nothing.
- **Hiding the host's modules** — already in place; the verdict did not
  move.
- **Redirecting a system path** — this **crashed** a different game outright.
- **Frida** — the instrumentation agent **kills** an ARM game process on this
  port, before it says anything at all. The same crash happens with no hooks
  in it, so it is the agent's presence and not the hook. One command in the
  port's own tools measures this.

If you want to instrument a game here, it has to be in place from the game's
very first instruction — which is what the port's own identity work does.

## The debugging channel is not in the way

A game that could see that a debugging channel was open would learn that it is
not a retail device. **It cannot.** The channel is closed to the apps on this
port, and it is closed in two places at once:

- the framework's own setting answers **0** to every caller that is not root,
  the system or the shell — so an app that asks whether debugging is enabled
  is told it is not;
- the kernel hides the socket the channel runs on from the processes that carry
  the identity, so a walk of the system's own socket table does not find it
  either.

The port's own side still sees its own channel, because it is the port's own
door, and it is what the person using the port debugs with.

## The honest summary

The anti-cheat's answer is a rate, not a fact, and the port's job is to
move that rate one run at a time. The games that die at an address their own
publisher wrote are not broken and are not going to be fixed here.
