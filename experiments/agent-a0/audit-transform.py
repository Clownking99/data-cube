"""Independently compare raw downloaded SDK JAR entries with derived build copies."""
import argparse,hashlib,json,pathlib,zipfile
LOCKS={
 'mcp-core-2.0.1.jar':('1217c23097ca3bd36121ef14daf14a55ff07aa3777e31b578894407bd98a3735','io.modelcontextprotocol.sdk.mcp-core','io.modelcontextprotocol.sdk.mcp.core'),
 'mcp-json-jackson3-2.0.1.jar':('af8c33709d139918cd75b9ea829b9fa95d0f9fb8eea6afb326de14bbdfadc0eb','io.modelcontextprotocol.sdk.mcp-json-jackson3','mcp.json.jackson3')}
def audit(originals,derived,out):
 rows=[]
 for name,(sha,before,after) in LOCKS.items():
  original=originals/name;candidate=derived/name
  assert hashlib.sha256(original.read_bytes()).hexdigest()==sha
  with zipfile.ZipFile(original) as a,zipfile.ZipFile(candidate) as b:
   assert a.namelist()==b.namelist();unchanged=[]
   assert not any(n.upper().startswith('META-INF/SIG-') or (n.upper().startswith('META-INF/') and n.upper().endswith(('.SF','.RSA','.DSA','.EC'))) for n in a.namelist())
   for entry in a.namelist():
    left=a.read(entry);right=b.read(entry)
    if entry=='META-INF/MANIFEST.MF':
     assert left.splitlines().count(('Automatic-Module-Name: '+before).encode())==1
     assert right==left.replace(('Automatic-Module-Name: '+before).encode(),('Automatic-Module-Name: '+after).encode())
    else:
     assert left==right;unchanged.append(dict(path=entry,sha256=hashlib.sha256(left).hexdigest()))
  rows.append(dict(file=name,originalSha256=sha,derivedSha256=hashlib.sha256(candidate.read_bytes()).hexdigest(),onlyChangedEntry='META-INF/MANIFEST.MF',unchangedEntries=unchanged))
 out.write_text(json.dumps(dict(passed=True,rows=rows),indent=2)+'\n',encoding='utf-8');print([(r['file'],r['originalSha256'],r['derivedSha256']) for r in rows])
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('originals',type=pathlib.Path);p.add_argument('derived',type=pathlib.Path);p.add_argument('out',type=pathlib.Path);a=p.parse_args();audit(a.originals,a.derived,a.out)
