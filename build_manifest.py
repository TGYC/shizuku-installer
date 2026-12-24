#!/usr/bin/env python3
"""Minimal Android binary XML (AXML) writer for a resource-less APK manifest."""
import struct

RES_IDS = {
    'theme': 0x01010000,
    'label': 0x01010001,
    'icon': 0x01010002,
    'name': 0x01010003,
    'launchMode': 0x0101001d,
    'mimeType': 0x01010026,
    'scheme': 0x01010027,
    'host': 0x01010028,
    'pathPattern': 0x0101002c,
    'exported': 0x01010010,
    'authorities': 0x01010018,
    'grantUriPermissions': 0x0101001b,
    'screenOrientation': 0x0101001e,
    'configChanges': 0x0101001f,
    'minSdkVersion': 0x0101020c,
    'versionCode': 0x0101021b,
    'versionName': 0x0101021c,
    'windowSoftInputMode': 0x0101022b,
    'targetSdkVersion': 0x01010270,
    'allowBackup': 0x01010280,
    'hardwareAccelerated': 0x010102d3,
    'supportsRtl': 0x010103af,
    'usesCleartextTraffic': 0x010104ec,
    'permission': 0x01010006,
    'enabled': 0x0101000e,
    'multiprocess': 0x01010013,
    'value': 0x01010024,
    'foregroundServiceType': 0x01010599,
}

TYPE_STRING = 0x03
TYPE_INT_DEC = 0x10
TYPE_INT_BOOLEAN = 0x12


def u16_len(n):
    return struct.pack('<H', n)


class Pool:
    def __init__(self):
        self.strings = []
        self.index = {}

    def add(self, s):
        if s in self.index:
            return self.index[s]
        i = len(self.strings)
        self.strings.append(s)
        self.index[s] = i
        return i

    def utf8_data(self):
        out = b''
        offsets = []
        for s in self.strings:
            offsets.append(len(out))
            ub = s.encode('utf-8')
            u16 = len(s.encode('utf-16-le')) // 2
            def enc(n):
                if n > 0x7F:
                    return bytes([0x80 | (n >> 8), n & 0xFF])
                return bytes([n])
            out += enc(u16) + enc(len(ub)) + ub + b'\x00'
        return offsets, out

    def chunk(self):
        offsets, data = self.utf8_data()
        n = len(self.strings)
        strings_start = 28 + 4 * n
        body = struct.pack('<IIIII', n, 0, 0x100, strings_start, 0)
        for o in offsets:
            body += struct.pack('<I', o)
        body += data
        while len(body) % 4:
            body += b'\x00'
        return struct.pack('<HHI', 0x0001, 28, 8 + len(body)) + body


WORDS_NS = 'http://schemas.android.com/apk/res/android'


class Node:
    def __init__(self, tag):
        self.tag = tag
        self.attrs = []   # (namespace_uri or None, name, kind, value)
        self.children = []


def attr(name, kind, value):
    return ('android', name, kind, value)


def plain(name, value):
    return (None, name, 'str', value)


ROOT = Node('manifest')
ROOT.attrs = [
    plain('package', 'io.minis.shizukuinstaller'),
    ('android', 'versionCode', 'int', 6),
    ('android', 'versionName', 'str', '1.5'),
]

n_sdk = Node('uses-sdk')
n_sdk.attrs = [
    ('android', 'minSdkVersion', 'int', 28),
    ('android', 'targetSdkVersion', 'int', 34),
]
ROOT.children.append(n_sdk)

for _perm in ['moe.shizuku.manager.permission.API_V23',
              'android.permission.QUERY_ALL_PACKAGES',
              'android.permission.INTERNET']:
    n_perm = Node('uses-permission')
    n_perm.attrs = [('android', 'name', 'str', _perm)]
    ROOT.children.append(n_perm)

n_app = Node('application')
n_app.attrs = [
    ('android', 'label', 'str', 'Shizuku 安装器'),
    ('android', 'allowBackup', 'bool', False),
    ('android', 'supportsRtl', 'bool', True),
    ('android', 'hardwareAccelerated', 'bool', True),
    ('android', 'usesCleartextTraffic', 'bool', False),
]
ROOT.children.append(n_app)

n_act = Node('activity')
n_act.attrs = [
    ('android', 'name', 'str', '.MainActivity'),
    ('android', 'exported', 'bool', True),
    ('android', 'launchMode', 'int', 2),  # singleTask：从文件管理器打开新文件时走 onNewIntent
    ('android', 'configChanges', 'hex', 0x4A0),
    ('android', 'screenOrientation', 'int', 1),
    ('android', 'theme', 'ref', 0x0103022E),  # @android:style/Theme.Material.NoActionBar
]
n_app.children.append(n_act)


def _filter(actions, categories, data_list):
    f = Node('intent-filter')
    for a in actions:
        n = Node('action')
        n.attrs = [('android', 'name', 'str', a)]
        f.children.append(n)
    for c in categories:
        n = Node('category')
        n.attrs = [('android', 'name', 'str', c)]
        f.children.append(n)
    for d in data_list:
        n = Node('data')
        n.attrs = d
        f.children.append(n)
    return f


# 桌面启动
n_act.children.append(_filter(
    ['android.intent.action.MAIN'],
    ['android.intent.category.LAUNCHER'],
    []))

# 只按 APK 的 MIME 关联；ZIP / octet-stream 范围太宽（会把 GameToday 的 12GB
# 游戏数据包之类也导到本 App），xapk/apks/apkm 改由下面的扩展名匹配。
n_act.children.append(_filter(
    ['android.intent.action.VIEW', 'android.intent.action.INSTALL_PACKAGE'],
    ['android.intent.category.DEFAULT'],
    [
        [('android', 'scheme', 'str', 'content')],
        [('android', 'scheme', 'str', 'file')],
        [('android', 'mimeType', 'str', 'application/vnd.android.package-archive')],
    ]))

# 按文件扩展名匹配（很多文件管理器只给 */* 或没有 MIME）
# 注意：Android 的 IntentFilter 只有同时声明 scheme 和 authority(host) 时才会检查
# pathPattern；只写 scheme 不写 host 时 path 会被忽略，*/* 就会匹配所有文件。
_ext_data = [
    [('android', 'scheme', 'str', 'content')],
    [('android', 'scheme', 'str', 'file')],
    [('android', 'host', 'str', '*')],
    [('android', 'mimeType', 'str', '*/*')],
]
for _pat in [r'.*\.xapk', r'.*\.apks', r'.*\.apkm', r'.*\.apk',
             r'.*\.XAPK', r'.*\.APKS', r'.*\.APKM', r'.*\.APK']:
    _ext_data.append([('android', 'pathPattern', 'str', _pat)])
n_act.children.append(_filter(
    ['android.intent.action.VIEW'],
    ['android.intent.category.DEFAULT'],
    _ext_data))

# GamesToday（com.hotplaygames.gt）下载完成后交出的 FileProvider URI。
# 只匹配它的 authority，不会影响文件管理器里的普通 zip。
n_act.children.append(_filter(
    ['android.intent.action.VIEW'],
    ['android.intent.category.DEFAULT'],
    [
        [('android', 'scheme', 'str', 'content')],
        [('android', 'host', 'str', 'com.hotplaygames.gt.fileProvider')],
        [('android', 'mimeType', 'str', '*/*')],
    ]))

# Shizuku API 的 provider（用于接收 Shizuku binder）
n_shz = Node('provider')
n_shz.attrs = [
    ('android', 'name', 'str', 'rikka.shizuku.ShizukuProvider'),
    ('android', 'authorities', 'str', 'io.minis.shizukuinstaller.shizuku'),
    ('android', 'enabled', 'bool', True),
    ('android', 'exported', 'bool', True),
    ('android', 'multiprocess', 'bool', False),
    ('android', 'permission', 'str', 'android.permission.INTERACT_ACROSS_USERS_FULL'),
]
n_app.children.append(n_shz)

# Shizuku v3 协议标记
n_md = Node('meta-data')
n_md.attrs = [
    ('android', 'name', 'str', 'moe.shizuku.client.V3_SUPPORT'),
    ('android', 'value', 'str', 'true'),
]
n_app.children.append(n_md)

def build():
    pool = Pool()
    # First: strings that carry a framework resource id (attribute names) must be
    # at the front of the pool, with the resource map parallel to them.
    res_ids = []
    attr_names = []
    def walk(node):
        for ns, name, kind, val in node.attrs:
            if ns == 'android' and name not in attr_names:
                attr_names.append(name)
        for c in node.children:
            walk(c)
    walk(ROOT)
    # sort by resource id so the map array is ascending (not required but canonical)
    attr_names.sort(key=lambda x: RES_IDS[x])
    for nm in attr_names:
        idx = pool.add(nm)
        assert idx == len(res_ids)
        res_ids.append(RES_IDS[nm])

    # rest of strings
    ns_uri_idx = pool.add(WORDS_NS)
    prefix_idx = pool.add('android')

    def collect(node):
        pool.add(node.tag)
        for ns, name, kind, val in node.attrs:
            if ns is None:
                pool.add(name)
            if kind == 'str':
                pool.add(val)
        for c in node.children:
            collect(c)
    collect(ROOT)

    out = b''
    # string pool
    out += pool.chunk()
    # resource map
    rmap = b''.join(struct.pack('<I', i) for i in res_ids)
    out += struct.pack('<HHI', 0x0180, 8, 8 + len(rmap)) + rmap

    # namespace start
    payload = struct.pack('<II', prefix_idx, ns_uri_idx)
    out += struct.pack('<HHIII', 0x0100, 16, 16 + len(payload), 1, 0xFFFFFFFF) + payload

    def emit_node(node):
        nonlocal out
        name_idx = pool.add(node.tag)
        # start element
        attrs_bytes = b''
        # 按资源 ID 升序输出属性（与 aapt 一致，部分系统解析路径依赖此顺序）
        def _akey(a):
            ns, nm = a[0], a[1]
            return (0, RES_IDS[nm]) if ns == 'android' else (1, 0)
        sorted_attrs = sorted(node.attrs, key=_akey)
        for ns, name, kind, val in sorted_attrs:
            ns_idx = ns_uri_idx if ns == 'android' else 0xFFFFFFFF
            name_idx_a = pool.add(name)
            if kind == 'str':
                v_idx = pool.add(val)
                raw = v_idx
                dtype, data = TYPE_STRING, v_idx
            elif kind == 'int':
                raw = 0xFFFFFFFF
                dtype, data = TYPE_INT_DEC, val & 0xFFFFFFFF
            elif kind == 'hex':
                raw = 0xFFFFFFFF
                dtype, data = 0x11, val & 0xFFFFFFFF
            elif kind == 'bool':
                raw = 0xFFFFFFFF
                dtype, data = TYPE_INT_BOOLEAN, (0xFFFFFFFF if val else 0)
            elif kind == 'ref':
                raw = 0xFFFFFFFF
                dtype, data = 0x01, val & 0xFFFFFFFF
            else:
                raise ValueError(kind)
            attrs_bytes += struct.pack('<III', ns_idx, name_idx_a, raw)
            attrs_bytes += struct.pack('<HBBI', 8, 0, dtype, data)
        ext = struct.pack('<IIHHHHHH', 0xFFFFFFFF, name_idx, 20, 20, len(node.attrs), 0, 0, 0)
        payload = ext + attrs_bytes
        out += struct.pack('<HHIII', 0x0102, 16, 16 + len(payload), 1, 0xFFFFFFFF) + payload
        for c in node.children:
            emit_node(c)
        end_payload = struct.pack('<II', 0xFFFFFFFF, name_idx)
        out += struct.pack('<HHIII', 0x0103, 16, 16 + len(end_payload), 1, 0xFFFFFFFF) + end_payload

    emit_node(ROOT)

    # namespace end
    out += struct.pack('<HHIII', 0x0101, 16, 16 + len(payload), 1, 0xFFFFFFFF) + payload
    # top-level XML chunk header (RES_XML_TYPE)
    out = struct.pack('<HHI', 0x0003, 8, 8 + len(out)) + out
    return out


if __name__ == '__main__':
    import sys
    out = sys.argv[1] if len(sys.argv) > 1 else 'AndroidManifest.xml'
    data = build()
    with open(out, 'wb') as f:
        f.write(data)
    print('wrote', out, len(data), 'bytes')
