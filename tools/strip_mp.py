#!/usr/bin/env python3
"""Removes the optional MethodParameters attribute from Java class files.
javac 21 and newer writes it for some inner and anonymous classes with a parameter that has no name; d8 of Android
build-tools 34 stops on such a class ("String.length() because <parameter1> is null"). The attribute only serves
reflection on parameter names, which the app does not use.   strip_mp.py DIR"""
import os, struct, sys

def strip(data):
    pos = 8
    n, = struct.unpack_from(">H", data, pos); pos += 2
    names = {}; i = 1
    while i < n:
        tag = data[pos]
        if tag == 1:
            ln, = struct.unpack_from(">H", data, pos + 1); names[i] = data[pos + 3:pos + 3 + ln]; pos += 3 + ln
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18): pos += 5
        elif tag in (5, 6): pos += 9; i += 1
        elif tag in (7, 8, 16, 19, 20): pos += 3
        elif tag == 15: pos += 4
        else: raise ValueError("constant pool tag %d" % tag)
        i += 1
    pos += 6                                             # access flags, this class, super class
    k, = struct.unpack_from(">H", data, pos); pos += 2 + 2 * k   # interfaces
    out = bytearray(data[:pos]); removed = 0
    for members in ("fields", "methods"):
        count, = struct.unpack_from(">H", data, pos); out += data[pos:pos + 2]; pos += 2
        for _ in range(count):
            head = data[pos:pos + 6]; ac, = struct.unpack_from(">H", data, pos + 6); pos += 8
            kept = []
            for _ in range(ac):
                name, ln = struct.unpack_from(">HI", data, pos)
                blob = data[pos:pos + 6 + ln]; pos += 6 + ln
                if members == "methods" and names.get(name) == b"MethodParameters": removed += 1
                else: kept.append(blob)
            out += head + struct.pack(">H", len(kept)) + b"".join(kept)
    out += data[pos:]                                    # class attributes
    return bytes(out), removed

total = 0
for root, _, files in os.walk(sys.argv[1]):
    for f in files:
        if f.endswith(".class"):
            p = os.path.join(root, f); d = open(p, "rb").read()
            if d[:4] != b"\xca\xfe\xba\xbe": continue
            new, r = strip(d)
            if r: open(p, "wb").write(new); total += r
print("MethodParameters attributes removed:", total)
