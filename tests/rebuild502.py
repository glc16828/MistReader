#!/usr/bin/env python3
"""Recreate exact locally signed APK from verified CI build and public binary patch."""
import base64,hashlib,json,pathlib,sys,zlib
old=pathlib.Path(sys.argv[1]).read_bytes()
patch=json.loads(pathlib.Path(sys.argv[2]).read_text())
assert len(old)==patch["oldSize"] and hashlib.sha256(old).hexdigest()==patch["oldSha"],"Wrong CI APK"
literal=zlib.decompress(base64.b64decode(patch["literal"]))
output=bytearray();offset=0
for step in patch["ops"]:
    if step[0]=="c":
        a,n=step[1:]
        assert a>=0 and n>=0 and a+n<=len(old)
        output.extend(old[a:a+n])
    else:
        assert step[0]=="l" and len(step)==2
        n=step[1];assert n>=0 and offset+n<=len(literal)
        output.extend(literal[offset:offset+n]);offset+=n
assert offset==len(literal) and len(output)==patch["newSize"] and hashlib.sha256(output).hexdigest()==patch["newSha"],"Signed reconstruction failed"
pathlib.Path(sys.argv[3]).write_bytes(output)
print("PASS exact signed APK reconstruction",hashlib.sha256(output).hexdigest(),len(output))
