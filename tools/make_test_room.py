#!/usr/bin/env python3
"""Generate a synthetic colored room point cloud in RoomScan's binary PLY format.
Used to test the in-app 3D viewer without a real scan."""
import struct, random, math, sys

random.seed(7)
pts = []  # (x,y,z,r,g,b)

def add(x, y, z, c, jitter=0.01):
    pts.append((x + random.uniform(-jitter, jitter),
                y + random.uniform(-jitter, jitter),
                z + random.uniform(-jitter, jitter), *c))

W, D, H = 4.0, 3.0, 2.5
N = 130  # grid density per meter

# Floor (warm gray) and ceiling (cool gray)
for i in range(int(W * N)):
    for j in range(int(D * N)):
        x, z = i / N, j / N
        add(x, 0.0, z, (150, 140, 130))
        if random.random() < 0.4:
            add(x, H, z, (90, 95, 110))

# Walls (4), tinted differently
for i in range(int(W * N)):
    for k in range(int(H * N)):
        x, y = i / N, k / N
        add(x, y, 0.0, (180, 120, 110))   # front wall reddish
        add(x, y, D, (110, 150, 180))     # back wall bluish
for j in range(int(D * N)):
    for k in range(int(H * N)):
        z, y = j / N, k / N
        add(0.0, y, z, (130, 175, 130))   # left wall greenish
        add(W, y, z, (175, 165, 120))     # right wall yellowish

# A "table" box near the middle
tx, tz, tw, td, th = 1.4, 1.0, 1.0, 0.6, 0.75
for i in range(int(tw * N)):
    for j in range(int(td * N)):
        add(tx + i / N, th, tz + j / N, (90, 60, 40))  # top
for i in range(int(tw * N)):
    for k in range(int(th * N)):
        add(tx + i / N, k / N, tz, (70, 45, 30))
        add(tx + i / N, k / N, tz + td, (70, 45, 30))

out = sys.argv[1] if len(sys.argv) > 1 else "test_room.ply"
with open(out, "wb") as f:
    header = (
        "ply\n"
        "format binary_little_endian 1.0\n"
        "comment synthetic test room\n"
        f"element vertex {len(pts)}\n"
        "property float x\nproperty float y\nproperty float z\n"
        "property uchar red\nproperty uchar green\nproperty uchar blue\n"
        "end_header\n"
    )
    f.write(header.encode("ascii"))
    for x, y, z, r, g, b in pts:
        f.write(struct.pack("<fffBBB", x, y, z, r, g, b))

print(f"wrote {out} with {len(pts):,} points")
