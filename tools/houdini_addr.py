#!/usr/bin/env python3
"""Resolve libhoudini.so virtual addresses to runtime addresses in a live process.

The donor blob is a PIE with two LOAD segments:

    LOAD0  off 0x000000  vaddr 0x000000  R E   (.text, .rodata, .eh_frame)
    LOAD1  off 0x63f798  vaddr 0x640798  RW    (.data.rel.ro, .data, .bss)

A PIE is mapped with a SINGLE load bias: every segment sits at
`bias + p_vaddr`.  The bias is recovered from the one mapping the loader
makes at file offset 0 (the first page of LOAD0):

    bias = map_start - p_vaddr(of the segment covering that file offset)

`vaddr == file offset` is TRUE only inside LOAD0 -- in LOAD1 the vaddr is
`file_offset + 0x1000` -- so anything that assumes `vaddr == file offset`
lands in the wrong place.  Worse, the part of LOAD1 past p_filesz (.bss) is
an ANONYMOUS mapping with no file offset at all, so a per-mapping lookup
finds nothing there and raises "not mapped".

This module therefore resolves everything through the single bias and only
uses /proc/<pid>/maps to (a) find the bias and (b) sanity-check that the
target address is actually mapped.

    from houdini_addr import HoudiniImage
    img = HoudiniImage.from_device(pid, '/run/media/lenovo/Dev/libhoudini/lib64/libhoudini.so')
    addr = img.addr(0x87AED4)
"""
import os
import struct
import subprocess

SERIAL = os.environ.get('ADB_SERIAL', '192.168.0.3:33445')


class HoudiniImage:
    def __init__(self, pid, path, segments, maps):
        self.pid = pid
        self.path = path
        self.segments = segments      # list of (off, vaddr, filesz, memsz) per LOAD
        self.maps = maps
        self._bias_cache = None

    # ---------- ELF program headers (host side) ----------
    @staticmethod
    def _segments(elf_path):
        out = subprocess.run(['readelf', '-lW', elf_path],
                             capture_output=True, text=True).stdout
        segs = []
        for line in out.splitlines():
            if not line.strip().startswith('LOAD'):
                continue
            p = line.split()
            # LOAD Offset VirtAddr PhysAddr FileSiz MemSiz Flg Align
            off = int(p[1], 16)
            vaddr = int(p[2], 16)
            filesz = int(p[4], 16)
            memsz = int(p[5], 16)
            segs.append((off, vaddr, filesz, memsz))
        return segs

    @classmethod
    def from_device(cls, pid, elf_path, serial=SERIAL):
        raw = subprocess.run(['adb', '-s', serial, 'shell', f'cat /proc/{pid}/maps'],
                             capture_output=True, text=True).stdout
        maps = []
        for line in raw.splitlines():
            p = line.split()
            if len(p) < 5:
                continue
            lo, hi = (int(x, 16) for x in p[0].split('-'))
            path = p[5] if len(p) > 5 else ''
            maps.append((lo, hi, p[1], int(p[2], 16), path))
        segs = cls._segments(elf_path)
        return cls(pid, elf_path, segs, maps)

    # ---------- address resolution ----------
    def _libhoudini_maps(self):
        return [m for m in self.maps if m[4].endswith('libhoudini.so')]

    def _bias(self):
        """The single PIE load bias, recovered from the mapping at file off 0.

        The loader always maps the first page of LOAD0 (file offset 0) so the
        code section is executable; that mapping's start minus the segment's
        p_vaddr is the bias for every segment in the image.
        """
        if self._bias_cache is not None:
            return self._bias_cache
        lh = sorted(self._libhoudini_maps(), key=lambda m: m[0])
        for lo, hi, perms, foff, path in lh:
            if foff != 0:
                continue
            for off, vaddr, filesz, memsz in self.segments:
                if off == 0:
                    self._bias_cache = lo - vaddr
                    return self._bias_cache
        # fall back: any file-backed mapping, aligned down to its segment
        for lo, hi, perms, foff, path in lh:
            for off, vaddr, filesz, memsz in self.segments:
                if off <= foff < off + filesz:
                    self._bias_cache = lo - (vaddr + (foff - off))
                    return self._bias_cache
        raise KeyError('libhoudini.so not mapped in this process')

    def build(self):
        """Return the resolved mapping list, for display."""
        bias = self._bias()
        out = []
        for lo, hi, perms, foff, path in sorted(self._libhoudini_maps(), key=lambda m: m[0]):
            out.append([lo - bias, hi - bias, lo, hi])
        self.segments_resolved = out
        return out

    def addr(self, vaddr):
        """Runtime address of a vaddr, via the single PIE load bias."""
        a = self._bias() + vaddr
        if not self._mapped(a):
            raise KeyError(f'vaddr 0x{vaddr:x} -> 0x{a:x} is not mapped')
        return a

    def _mapped(self, addr):
        for lo, hi, perms, foff, path in self.maps:
            if lo <= addr < hi:
                return True
        return False

    def read(self, vaddr, count):
        a = self.addr(vaddr)
        out = subprocess.run(
            ['adb', '-s', SERIAL, 'exec-out',
             f'dd if=/proc/{self.pid}/mem bs=1 skip={a} count={count} '
             f'iflag=skip_bytes,count_bytes 2>/dev/null'],
            capture_output=True).stdout
        return out

    def u32(self, vaddr):
        d = self.read(vaddr, 4)
        if len(d) < 4:
            raise OSError(f'short read at 0x{vaddr:x}')
        return struct.unpack('<I', d)[0]

    def u64(self, vaddr):
        d = self.read(vaddr, 8)
        if len(d) < 8:
            raise OSError(f'short read at 0x{vaddr:x}')
        return struct.unpack('<Q', d)[0]


if __name__ == '__main__':
    import sys
    pid = sys.argv[1] if len(sys.argv) > 1 else '11915'
    elf = '/run/media/lenovo/Dev/libhoudini/lib64/libhoudini.so'
    img = HoudiniImage.from_device(pid, elf)
    for vstart, vend, mstart, mend in img.build():
        print(f'vaddr 0x{vstart:08x}-0x{vend:08x}  ->  mem 0x{mstart:016x}-0x{mend:016x}')
    for v in (0x87AED4, 0x87AED8, 0x87AEDC, 0x87AEF8, 0x87AF00, 0x87AF04,
              0x87AF08, 0x87AF0C, 0x87AF10, 0x87AF20, 0x87AF30, 0x87AF50, 0x87AF68):
        try:
            print(f'  0x{v:08x} -> mem 0x{img.addr(v):016x}  value=0x{img.u32(v):08x}')
        except Exception as e:
            print(f'  0x{v:08x} -> ERROR {e}')
