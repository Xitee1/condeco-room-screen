"""cpio_add.py IN.cpio OUT.cpio NAME DATAFILE MODE UID GID
Inserts a new regular-file entry (newc format) just before the TRAILER!!! entry.
If NAME already exists, aborts (use cpio_replace.py instead)."""
import sys
src, dst, name, datafile, mode, uid, gid = sys.argv[1:8]
b = open(src, "rb").read(); data = open(datafile, "rb").read()
def al(n): return (n + 3) & ~3
# find all entries, abort if name exists; locate TRAILER start
off = 0; trailer_off = None
while True:
    h = b[off:off + 110]; assert h[:6] == b"070701"
    f = [int(h[6 + 8 * i:14 + 8 * i], 16) for i in range(13)]
    namesize, filesize = f[11], f[6]
    nm = b[off + 110:off + 110 + namesize - 1].decode()
    assert nm != name, f"'{name}' already present"
    if nm == "TRAILER!!!":
        trailer_off = off; break
    off = al(al(off + 110 + namesize) + filesize)
# build new entry (reuse first entry's ino+1 is irrelevant; use 0)
def entry(nm, data, mode, uid, gid, ino=0, nlink=1):
    nb = nm.encode() + b"\0"
    fields = [ino, int(mode, 8), int(uid), int(gid), nlink, 0, len(data),
              0, 0, 0, 0, len(nb), 0]
    hdr = b"070701" + b"".join(b"%08x" % v for v in fields) + nb
    hdr += b"\0" * (al(len(hdr)) - len(hdr))
    out = hdr + data
    out += b"\0" * (al(len(out)) - len(out))
    return out
new = entry(name, data, mode, uid, gid)
out = b[:trailer_off] + new + b[trailer_off:]
# pad to 512
out += b"\0" * ((-len(out)) % 512)
open(dst, "wb").write(out)
print(f"added '{name}' ({len(data)} bytes) before TRAILER, total {len(out)} bytes")
