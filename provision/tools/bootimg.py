"""Android boot image (header v0) tool.
  bootimg.py info   BOOT.img
  bootimg.py unpack BOOT.img OUTDIR      -> header.json, kernel, ramdisk, second
  bootimg.py pack   OUTDIR NEW.img       -> rebuilds image from header.json + parts (id recomputed)"""
import hashlib, json, os, struct, sys

HDR = "<8s10I16s512s32s1024s"   # magic, kernel_size, kernel_addr, ramdisk_size, ramdisk_addr,
                                 # second_size, second_addr, tags_addr, page_size, header_version/unused,
                                 # os_version, name, cmdline, id, extra_cmdline
FIELDS = ["magic", "kernel_size", "kernel_addr", "ramdisk_size", "ramdisk_addr", "second_size",
          "second_addr", "tags_addr", "page_size", "header_version", "os_version", "name",
          "cmdline", "id", "extra_cmdline"]

def pad(n, p): return (n + p - 1) // p * p

def read(path):
    b = open(path, "rb").read()
    h = dict(zip(FIELDS, struct.unpack_from(HDR, b, 0)))
    assert h["magic"] == b"ANDROID!", "no ANDROID! magic"
    p = h["page_size"]; off = p
    parts = {}
    for name in ("kernel", "ramdisk", "second"):
        n = h[name + "_size"]; parts[name] = b[off:off + n]; off += pad(n, p)
    h["_used_bytes"] = off
    return h, parts

def show(h):
    for k in FIELDS:
        v = h[k]
        if isinstance(v, bytes): v = v.rstrip(b"\0").decode("latin-1") if k != "id" else v.hex()
        elif k.endswith("addr"): v = hex(v)
        print(f"{k:15s} {v}")
    ov = h["os_version"]
    print(f"{'os_version dec':15s} Android {ov >> 25 & 0x7f}.{ov >> 18 & 0x7f}.{ov >> 11 & 0x7f}, patch {(ov & 0x7ff) >> 4 + 2000 if False else 2000 + ((ov & 0x7ff) >> 4)}-{ov & 0xf:02d}")
    print(f"{'used bytes':15s} {h['_used_bytes']}")

def unpack(img, out):
    h, parts = read(img); os.makedirs(out, exist_ok=True)
    for k, v in parts.items(): open(os.path.join(out, k), "wb").write(v)
    j = {k: (v.hex() if isinstance(v, bytes) else v) for k, v in h.items() if not k.startswith("_")}
    json.dump(j, open(os.path.join(out, "header.json"), "w"), indent=1)
    show(h)

def pack(src, out):
    j = json.load(open(os.path.join(src, "header.json")))
    h = {k: (bytes.fromhex(v) if isinstance(v, str) else v) for k, v in j.items()}
    parts = {k: open(os.path.join(src, k), "rb").read() for k in ("kernel", "ramdisk", "second")}
    for k, v in parts.items(): h[k + "_size"] = len(v)
    sha = hashlib.sha1()
    for k in ("kernel", "ramdisk", "second"):
        sha.update(parts[k]); sha.update(struct.pack("<I", len(parts[k])))
    h["id"] = sha.digest().ljust(32, b"\0")
    p = h["page_size"]
    hdr = struct.pack(HDR, *[h[k] for k in FIELDS])
    data = hdr.ljust(p, b"\0")
    for k in ("kernel", "ramdisk", "second"):
        data += parts[k].ljust(pad(len(parts[k]), p), b"\0")
    open(out, "wb").write(data)
    print("written", out, len(data), "bytes")

if __name__ == "__main__":
    c = sys.argv[1]
    if c == "info": show(read(sys.argv[2])[0])
    elif c == "unpack": unpack(sys.argv[2], sys.argv[3])
    elif c == "pack": pack(sys.argv[2], sys.argv[3])
