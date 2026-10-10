"""Compile only external synthetic probe; copy all classes from specified tested stage."""
import argparse,hashlib,json,pathlib,subprocess
ROOT=pathlib.Path(__file__).resolve().parents[2]
def main():
 p=argparse.ArgumentParser();p.add_argument('testedClasses',type=pathlib.Path);p.add_argument('output',type=pathlib.Path);a=p.parse_args();out=a.output.resolve();out.mkdir(parents=True,exist_ok=False);classes=out/'classes/agent/a0';classes.mkdir(parents=True)
 sources=sorted((a.testedClasses.resolve()/'agent/a0').glob('*.class'));assert sources
 identities=[]
 for f in sources:
  if f.is_symlink():raise ValueError('class symlink')
  raw=f.read_bytes();(classes/f.name).write_bytes(raw);identities.append(dict(path=str(f),sha256=hashlib.sha256(raw).hexdigest()))
 source=ROOT/'experiments/agent-a0/src/probe/java/agent/a0/CoexistProbe.java';argv=['D:/jvms_v2.1.6_amd64/store/jdk-25.0.1+8/bin/javac.exe','-encoding','UTF-8','-cp',str(classes.parents[1]),'-d',str(classes.parents[1]),str(source)]
 r=subprocess.run(argv,capture_output=True,timeout=30);(out/'stdout.bin').write_bytes(r.stdout);(out/'stderr.bin').write_bytes(r.stderr)
 (out/'result.json').write_text(json.dumps(dict(argv=argv,actualExit=r.returncode,sourceSha256=hashlib.sha256(source.read_bytes()).hexdigest(),scriptSha256=hashlib.sha256(pathlib.Path(__file__).read_bytes()).hexdigest(),testedClasses=identities,outputClasses=[dict(path=str(f),sha256=hashlib.sha256(f.read_bytes()).hexdigest()) for f in sorted(classes.glob('*.class'))]),indent=2)+'\n',encoding='utf-8')
 return r.returncode
if __name__=='__main__':raise SystemExit(main())
