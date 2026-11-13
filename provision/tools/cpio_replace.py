"""cpio_replace.py IN.cpio OUT.cpio NAME NEWFILE
Rewrites a newc cpio archive, replacing the data of entry NAME with NEWFILE.
All other entries (names, modes, uid/gid, data) are copied unchanged."""
import sys
src, dst, target, newfile = sys.argv[1:5]
b = open(src, "rb").read(); new = open(newfile, "rb").read()
def al(n): return (n + 3) & ~3
out = bytearray(); off = 0; replaced = 0
while True:
    h = b[off:off + 110]; assert h[:6] == b"070701", f"bad magic at {off}"
    f = [int(h[6 + 8 * i:14 + 8 * i], 16) for i in range(13)]
    namesize, filesize = f[11], f[6]
    name = b[off + 110:off + 110 + namesize - 1].decode()
    doff = al(off + 110 + namesize); data = b[doff:doff + filesize]
    if name == target:
        data = new; f[6] = len(new); replaced += 1
    out += b"070701" + b"".join(b"%08x" % v for v in f) + name.encode() + b"\0"
    out += b"\0" * (al(len(out)) - len(out))
    out += data
    out += b"\0" * (al(len(out)) - len(out))
    off = al(doff + filesize)
    if name == "TRAILER!!!": break
out += b"\0" * ((-len(out)) % 512)
open(dst, "wb").write(out)
print(f"replaced {replaced}x '{target}', {len(out)} bytes")
assert replaced == 1
