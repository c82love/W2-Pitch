#!/usr/bin/env python3
"""
W2-Pitch build helper: turns a rigged glTF pitcher (.glb) into the small file the app draws
(app/assets/pitcher3d.w2m). Runs in GitHub Actions on the private model only; neither the
.glb nor the .w2m is ever committed (see .gitignore).

Plain Python 3, no extra packages.

What goes in: materials as colours, vertices (position, normal, up to 4 bone weights),
triangles, and for each frame of the first animation the 3x4 matrix of every bone and of
every mesh that rides on a bone. Heavy round parts (head, ball) are thinned a little.
"""
import json, math, struct, sys

FPS = 30.0
START = 1.0          # the set position starts here; frames before it are not kept
THIN = {'Head_Skin': 0.014, 'Baseball': 0.02, 'Glove_L': 0.01}   # grid size in metres for thinning

CT = {5120: 'b', 5121: 'B', 5122: 'h', 5123: 'H', 5125: 'I', 5126: 'f'}
NC = {'SCALAR': 1, 'VEC2': 2, 'VEC3': 3, 'VEC4': 4, 'MAT4': 16}


def load(path):
    b = open(path, 'rb').read()
    if b[:4] != b'glTF':
        raise SystemExit('not a .glb file')
    jl = struct.unpack('<I', b[12:16])[0]
    j = json.loads(b[20:20 + jl])
    o = 20 + jl
    bl = struct.unpack('<I', b[o:o + 4])[0]
    return j, b[o + 8:o + 8 + bl]


def acc(j, binb, i):
    a = j['accessors'][i]
    bv = j['bufferViews'][a['bufferView']]
    t = CT[a['componentType']]
    n = NC[a['type']]
    sz = struct.calcsize('<' + t)
    stride = bv.get('byteStride', 0) or sz * n
    off = bv.get('byteOffset', 0) + a.get('byteOffset', 0)
    out = []
    for k in range(a['count']):
        v = list(struct.unpack_from('<' + t * n, binb, off + k * stride))
        if a.get('normalized') and t != 'f':
            m = {'B': 255, 'H': 65535, 'b': 127, 'h': 32767}[t]
            v = [x / m for x in v]
        out.append(v)
    return out


def mmul(a, b):
    return [[sum(a[r][k] * b[k][c] for k in range(4)) for c in range(4)] for r in range(4)]


def qmat(q, t, s):
    x, y, z, w = q
    r = [[1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w)],
         [2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w)],
         [2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y)]]
    return [[r[0][0] * s[0], r[0][1] * s[1], r[0][2] * s[2], t[0]],
            [r[1][0] * s[0], r[1][1] * s[1], r[1][2] * s[2], t[1]],
            [r[2][0] * s[0], r[2][1] * s[1], r[2][2] * s[2], t[2]],
            [0, 0, 0, 1]]


def slerp(a, b, t):
    d = sum(x * y for x, y in zip(a, b))
    if d < 0:
        b = [-x for x in b]
        d = -d
    if d > 0.9995:
        r = [x + (y - x) * t for x, y in zip(a, b)]
    else:
        th = math.acos(d)
        s = math.sin(th)
        r = [(math.sin((1 - t) * th) * x + math.sin(t * th) * y) / s for x, y in zip(a, b)]
    n = math.sqrt(sum(x * x for x in r))
    return [x / n for x in r]


class Model:
    def __init__(self, path):
        self.j, self.bin = load(path)
        self.N = self.j['nodes']
        self.parent = {}
        for i, n in enumerate(self.N):
            for c in n.get('children', []):
                self.parent[c] = i
        self.anim = self.j['animations'][0] if self.j.get('animations') else None
        self.chan = []
        if self.anim:
            for ch in self.anim['channels']:
                smp = self.anim['samplers'][ch['sampler']]
                p = ch['target']['path']
                if p not in ('translation', 'rotation', 'scale'):
                    continue
                tt = [v[0] for v in acc(self.j, self.bin, smp['input'])]
                vv = acc(self.j, self.bin, smp['output'])
                if smp.get('interpolation') == 'CUBICSPLINE':
                    vv = [vv[3 * k + 1] for k in range(len(tt))]
                self.chan.append((ch['target']['node'], p, tt, vv, smp.get('interpolation', 'LINEAR')))
        self.length = max([c[2][-1] for c in self.chan] or [0.0])

    def pose(self, t):
        T = {}
        for i, n in enumerate(self.N):
            T[i] = [list(n.get('translation', [0, 0, 0])), list(n.get('rotation', [0, 0, 0, 1])), list(n.get('scale', [1, 1, 1]))]
        for node, p, tt, vv, ip in self.chan:
            tc = min(max(t, tt[0]), tt[-1])
            k = 0
            while k < len(tt) - 2 and tt[k + 1] <= tc:
                k += 1
            f = 0 if tt[k + 1] == tt[k] or ip == 'STEP' else (tc - tt[k]) / (tt[k + 1] - tt[k])
            if p == 'rotation':
                v = slerp(vv[k], vv[k + 1], f)
            else:
                v = [a + (b - a) * f for a, b in zip(vv[k], vv[k + 1])]
            T[node][{'translation': 0, 'rotation': 1, 'scale': 2}[p]] = v
        L = {}
        for i, n in enumerate(self.N):
            if 'matrix' in n:
                m = n['matrix']
                L[i] = [[m[c * 4 + r] for c in range(4)] for r in range(4)]
            else:
                L[i] = qmat(T[i][1], T[i][0], T[i][2])
        G = {}

        def gm(i):
            if i not in G:
                G[i] = L[i] if i not in self.parent else mmul(gm(self.parent[i]), L[i])
            return G[i]

        for i in range(len(self.N)):
            gm(i)
        return G


def srgb(c):
    c = max(0.0, min(1.0, c))
    return 12.92 * c if c <= 0.0031308 else 1.055 * c ** (1 / 2.4) - 0.055


def thin(P, Nn, J, W, I, cell):
    """vertex clustering: vertices in one grid cell become one"""
    key = {}
    remap = []
    nP, nN, nJ, nW = [], [], [], []
    for k, p in enumerate(P):
        q = (round(p[0] / cell), round(p[1] / cell), round(p[2] / cell))
        if q not in key:
            key[q] = len(nP)
            nP.append(list(p))
            nN.append(list(Nn[k]))
            nJ.append(J[k])
            nW.append(W[k])
            cnt = 1
        else:
            m = key[q]
            nN[m] = [a + b for a, b in zip(nN[m], Nn[k])]
        remap.append(key[q])
    nI = []
    for a, b, c in I:
        a, b, c = remap[a], remap[b], remap[c]
        if a != b and b != c and a != c:
            nI.append((a, b, c))
    for k in range(len(nN)):
        l = math.sqrt(sum(x * x for x in nN[k])) or 1
        nN[k] = [x / l for x in nN[k]]
    return nP, nN, nJ, nW, nI


def main(src, dst):
    m = Model(src)
    j = m.j
    skin = j['skins'][0]
    joints = skin['joints']
    ibm_flat = acc(j, m.bin, skin['inverseBindMatrices'])
    ibm = [[[v[c * 4 + r] for c in range(4)] for r in range(4)] for v in ibm_flat]
    names = {n.get('name', ''): i for i, n in enumerate(m.N)}

    mats = []
    for mt in j['materials']:
        c = mt.get('pbrMetallicRoughness', {}).get('baseColorFactor', [0.8, 0.8, 0.8, 1])
        r, g, b = [int(round(srgb(x) * 255)) for x in c[:3]]
        mats.append((0xFF << 24) | (r << 16) | (g << 8) | b)
    ball_mat = -1
    for k, mt in enumerate(j['materials']):
        if mt.get('name', '').lower() in ('ball', 'baseball'):
            ball_mat = k

    # matrix slots: 0..len(joints)-1 bones; then one per rigid mesh node
    slots = list(range(len(joints)))
    rigid = {}
    P, Nn, J, W, T = [], [], [], [], []
    for ni, n in enumerate(m.N):
        if 'mesh' not in n:
            continue
        skinned = 'skin' in n
        if not skinned:
            rigid[ni] = len(slots)
            slots.append(('node', ni))
        for pr in j['meshes'][n['mesh']]['primitives']:
            if pr.get('mode', 4) != 4:
                continue
            at = pr['attributes']
            pp = acc(j, m.bin, at['POSITION'])
            nn = acc(j, m.bin, at['NORMAL']) if 'NORMAL' in at else [[0, 1, 0]] * len(pp)
            if skinned:
                jj = acc(j, m.bin, at['JOINTS_0'])
                ww = acc(j, m.bin, at['WEIGHTS_0'])
            else:
                jj = [[rigid[ni], 0, 0, 0]] * len(pp)
                ww = [[1.0, 0, 0, 0]] * len(pp)
            ii = acc(j, m.bin, pr['indices'])
            ii = [ii[k][0] for k in range(len(ii))]
            tris = [(ii[k], ii[k + 1], ii[k + 2]) for k in range(0, len(ii) - 2, 3)]
            cell = THIN.get(n.get('name', ''))
            if cell:
                pp, nn, jj, ww, tris = thin(pp, nn, jj, ww, tris, cell)
            base = len(P)
            mat = pr.get('material', 0)
            for k in range(len(pp)):
                s = sum(ww[k]) or 1
                P.append(pp[k])
                Nn.append(nn[k])
                J.append([int(x) for x in jj[k]])
                W.append([x / s for x in ww[k]])
            for a, b, c in tris:
                T.append((base + a, base + b, base + c, mat))

    def mats_at(t):
        G = m.pose(t)
        out = []
        for s in slots:
            if isinstance(s, tuple):
                M = G[s[1]]
            else:
                M = mmul(G[joints[s]], ibm[s])
            out.append([M[r][c] for r in range(3) for c in range(4)])
        return G, out

    # size and feet from the set position
    G0, M0 = mats_at(START)

    def skinned_pos(Ms, k):
        x = y = z = 0.0
        p = P[k]
        for q in range(4):
            w = W[k][q]
            if w == 0:
                continue
            a = Ms[J[k][q]]
            x += w * (a[0] * p[0] + a[1] * p[1] + a[2] * p[2] + a[3])
            y += w * (a[4] * p[0] + a[5] * p[1] + a[6] * p[2] + a[7])
            z += w * (a[8] * p[0] + a[9] * p[1] + a[10] * p[2] + a[11])
        return x, y, z

    ys = [skinned_pos(M0, k)[1] for k in range(len(P))]
    foot, top = min(ys), max(ys)

    # release: the first moment the ball is well away from the throwing hand
    rel = -1.0
    hand = names.get('hand_R')
    ballnode = names.get('Baseball')
    frames = []
    nf = int((m.length - START) * FPS) + 1
    for f in range(nf):
        t = START + f / FPS
        G, Ms = mats_at(t)
        frames.append(Ms)
        if rel < 0 and hand is not None and ballnode is not None:
            a, b = G[hand], G[ballnode]
            d = math.sqrt(sum((a[r][3] - b[r][3]) ** 2 for r in range(3)))
            if d > 0.25 and t > START + 0.5:
                rel = t - 1 / FPS
    if rel < 0:
        rel = START + 0.7 * (m.length - START)

    with open(dst, 'wb') as o:
        o.write(b'W2M1')
        o.write(struct.pack('<6i', len(mats), len(P), len(T), len(slots), len(frames), ball_mat))
        o.write(struct.pack('<5f', FPS, START, rel, foot, top - foot))
        o.write(struct.pack('<%di' % len(mats), *[x - (1 << 32) if x >= (1 << 31) else x for x in mats]))
        for k in range(len(P)):
            o.write(struct.pack('<6f', P[k][0], P[k][1], P[k][2], Nn[k][0], Nn[k][1], Nn[k][2]))
            o.write(struct.pack('<4B', *[max(0, min(255, x)) for x in J[k]]))
            o.write(struct.pack('<4f', *W[k]))
        for a, b, c, mt in T:
            o.write(struct.pack('<4i', a, b, c, mt))
        for Ms in frames:
            for a in Ms:
                o.write(struct.pack('<12f', *a))
    print('pitcher3d: %d vertices, %d triangles, %d frames, release %.2f s, height %.2f m' % (len(P), len(T), len(frames), rel, top - foot))


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2])
