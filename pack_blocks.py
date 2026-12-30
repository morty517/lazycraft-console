#!/usr/bin/env python3
"""data/blocks.json из LazyCraft -> src/main/resources/blocks.bin.gz.  python3 pack_blocks.py путь/к/blocks.json"""
import json, struct, gzip, sys, os
b = json.load(open(sys.argv[1])); g = b['quads']; assert not any(None in q for q in g), 'в табличке битые грани'
o = bytearray(struct.pack('>I', len(g)))
for q in g: o += struct.pack('>b3B12h', *q)
o += struct.pack('>I', len(b['sets']))
for s in b['sets']: o += struct.pack('>BHH', s[0], s[1], len(s) - 2) + struct.pack('>%dH' % (len(s) - 2), *s[2:])
o += struct.pack('>I', len(b['states'])) + struct.pack('>%dH' % len(b['states']), *b['states'])
open(os.path.join(os.path.dirname(os.path.abspath(__file__)), 'src/main/resources/blocks.bin.gz'), 'wb').write(gzip.compress(bytes(o), 9, mtime=0))
