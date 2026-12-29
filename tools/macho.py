#!/usr/bin/env python3
"""Mach-O helper for the macOS build made on Linux (no Apple tools needed).
   macho.py info FILE...            architecture, minimum macOS, linked libraries, code signature of each file
   macho.py check-app APP ARCH      every Mach-O file inside the bundle: right architecture, only system libraries, the
                                    embedded signature fits the file (page hashes); arm64 files must be signed
   macho.py thin IN ARCH OUT        takes one architecture (arm64 | x86_64) out of a universal file"""
import os, struct, sys

CPU = {0x01000007: "x86_64", 0x0100000C: "arm64"}

def slices(b):
    """[(arch, offset, size)] of a thin or universal Mach-O; [] when the data is not Mach-O"""
    if len(b) < 32: return []
    m = struct.unpack(">I", b[:4])[0]
    if m == 0xCAFEBABE:
        n = struct.unpack(">I", b[4:8])[0]
        if n > 16: return []                      # Java class files share this magic number
        out = []
        for i in range(n):
            cpu, _, off, size, _ = struct.unpack(">iiIII", b[8 + i * 20:28 + i * 20])
            out.append((CPU.get(cpu & 0xFFFFFFFF, hex(cpu)), off, size))
        return out
    if struct.unpack("<I", b[:4])[0] == 0xFEEDFACF:
        cpu = struct.unpack("<I", b[4:8])[0]
        return [(CPU.get(cpu, hex(cpu)), 0, len(b))]
    return []

def info(b, off):
    _, _, _, ftype, ncmds, _, flags = struct.unpack("<IiiIIII", b[off:off + 28])
    r = {"type": {1: "object", 2: "executable", 6: "dylib", 8: "bundle"}.get(ftype, str(ftype)), "libs": [], "signed": False, "min": "?", "sdk": "?", "rpath": []}
    p = off + 32
    v = lambda x: "%d.%d" % (x >> 16, (x >> 8) & 255)
    for _ in range(ncmds):
        cmd, size = struct.unpack("<II", b[p:p + 8]); c = cmd & 0x7FFFFFFF
        if c == 0x24: a, s = struct.unpack("<II", b[p + 8:p + 16]); r["min"], r["sdk"] = v(a), v(s)
        elif c == 0x32: _, a, s = struct.unpack("<III", b[p + 8:p + 20]); r["min"], r["sdk"] = v(a), v(s)
        elif c in (0x0C, 0x18, 0x1F): o = struct.unpack("<I", b[p + 8:p + 12])[0]; r["libs"].append(b[p + o:p + size].split(b"\0")[0].decode())
        elif c == 0x1C: o = struct.unpack("<I", b[p + 8:p + 12])[0]; r["rpath"].append(b[p + o:p + size].split(b"\0")[0].decode())
        elif c == 0x1D: r["signed"] = True
        p += size
    return r

def signature(b, off=0):
    """Reads the embedded code signature of one Mach-O part and checks its page hashes against the file contents.
       -> None (not signed) or {"ok": all hashes fit, "adhoc": no certificate, "linker": made by the linker, "runtime": hardened runtime, "id": identifier}"""
    import hashlib
    _, _, _, _, ncmds, _, _ = struct.unpack("<IiiIIII", b[off:off + 28]); p = off + 32; sig = None
    for _ in range(ncmds):
        cmd, size = struct.unpack("<II", b[p:p + 8])
        if cmd == 0x1D: sig = struct.unpack("<II", b[p + 8:p + 16])
        p += size
    if not sig: return None
    so = off + sig[0]; magic, _, count = struct.unpack(">III", b[so:so + 12])
    if magic != 0xFADE0CC0: return {"ok": False, "why": "no signature blob"}
    for i in range(count):
        kind, bo = struct.unpack(">II", b[so + 12 + i * 8:so + 20 + i * 8])
        if kind != 0: continue                                    # 0 = code directory
        c = so + bo
        magic, _, version, flags, hash_off, ident_off, _, n_code, code_limit, hash_size, hash_type, _, page_shift = struct.unpack(">IIIIIIIIIBBBB", b[c:c + 40])
        if magic != 0xFADE0C02: return {"ok": False, "why": "no code directory"}
        h = {1: hashlib.sha1, 2: hashlib.sha256}.get(hash_type)
        if not h: return {"ok": False, "why": "hash type %d" % hash_type}
        page = 1 << page_shift; ok = True
        for k in range(n_code):
            lo = k * page; hi = min(lo + page, code_limit)
            if h(b[off + lo:off + hi]).digest()[:hash_size] != b[c + hash_off + k * hash_size:c + hash_off + (k + 1) * hash_size]: ok = False; break
        return {"ok": ok, "adhoc": bool(flags & 0x2), "linker": bool(flags & 0x20000), "runtime": bool(flags & 0x10000), "id": b[c + ident_off:].split(b"\0")[0].decode(), "pages": n_code}
    return {"ok": False, "why": "no code directory"}

def main():
    a = sys.argv[1:]
    if not a: print(__doc__); return 1
    if a[0] == "info":
        for f in a[1:]:
            b = open(f, "rb").read()
            for arch, off, size in slices(b):
                i = info(b, off)
                g = signature(b, off)
                sg = "NOT signed" if not g else ("signature BROKEN (%s)" % g.get("why", "page hashes do not fit")) if not g["ok"] else "signed (%s%s, id %s, %d pages verified)" % ("ad hoc" if g["adhoc"] else "certificate", ", by the linker" if g["linker"] else "", g["id"], g["pages"])
                print("%s [%s] %s, %d bytes, macOS >= %s (SDK %s), %s" % (f, arch, i["type"], size, i["min"], i["sdk"], sg))
                for l in i["libs"]: print("    " + l)
                for l in i["rpath"]: print("    rpath " + l)
        return 0
    if a[0] == "thin":
        b = open(a[1], "rb").read()
        for arch, off, size in slices(b):
            if arch == a[2]:
                open(a[3], "wb").write(b[off:off + size]); return 0
        print("no %s in %s" % (a[2], a[1])); return 1
    if a[0] == "check-app":
        bad = 0; n = 0; unsigned = []; mins = set(); kinds = {}
        for root, _, files in os.walk(a[1]):
            for f in files:
                p = os.path.join(root, f)
                if os.path.islink(p): continue
                with open(p, "rb") as h: head = h.read(4)
                if head not in (b"\xcf\xfa\xed\xfe", b"\xca\xfe\xba\xbe"): continue
                b = open(p, "rb").read(); sl = slices(b)
                if not sl: continue
                n += 1
                if [s[0] for s in sl] != [a[2]]: print("  WRONG ARCHITECTURE", p, [s[0] for s in sl]); bad += 1; continue
                i = info(b, 0); mins.add(i["min"])
                g = signature(b, 0)
                if not g: unsigned.append(os.path.relpath(p, a[1]))
                elif not g["ok"]: print("  BROKEN SIGNATURE", p, g.get("why", "page hashes do not fit the file")); bad += 1
                else: kinds["ad hoc" if g["adhoc"] else "certificate"] = kinds.get("ad hoc" if g["adhoc"] else "certificate", 0) + 1
                for l in i["libs"]:
                    if not l.startswith(("/usr/lib/", "/System/Library/", "@rpath/", "@loader_path/", "@executable_path/")): print("  FOREIGN LIBRARY", p, l); bad += 1
        print("  %d Mach-O files, all %s, minimum macOS: %s; signatures verified against the files: %s; without code signature: %d %s" % (n, a[2], ", ".join(sorted(mins)), kinds, len(unsigned), unsigned[:6]))
        if a[2] == "arm64" and unsigned: print("  UNSIGNED arm64 CODE (macOS on Apple Silicon refuses to run it)"); bad += 1
        return 1 if bad or n == 0 else 0
    print(__doc__); return 1

if __name__ == "__main__": sys.exit(main())
