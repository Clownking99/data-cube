"""One explicit image-runtime probe, bounded by an owned Job; no application launch."""
import argparse,hashlib,importlib.util,json,os,pathlib,subprocess,time
ROOT=pathlib.Path(__file__).resolve().parents[2]
def main():
 p=argparse.ArgumentParser();p.add_argument('image',type=pathlib.Path);p.add_argument('output',type=pathlib.Path);p.add_argument('--classes',type=pathlib.Path);a=p.parse_args();image=a.image.resolve();out=a.output.resolve();out.mkdir(exist_ok=False,parents=True)
 campaign=out.parent;env={k:os.environ[k] for k in ('SystemRoot','WINDIR','PATH','COMSPEC','PATHEXT') if k in os.environ}
 env.update(HOME=str(campaign/'home'),USERPROFILE=str(campaign/'home'),TEMP=str(campaign/'temp'),TMP=str(campaign/'temp'))
 java=image/'runtime/bin/java.exe';argv=[str(java),'-Duser.home='+str(campaign/'home'),'-Djava.io.tmpdir='+str(campaign/'temp')]
 if a.classes:
  argv+=['--add-modules','com.datacube,jdk.httpserver','--add-opens=com.datacube.merged.module/io.modelcontextprotocol.client.transport=ALL-UNNAMED','-Da0.productionProbe=true','-cp',str(a.classes.resolve()),'agent.a0.CoexistProbe']
 else:argv+=['--add-opens=agent.a0.merged.module/io.modelcontextprotocol.client.transport=agent.a0','-Da0.module=agent.a0','-m','agent.a0/agent.a0.Experiment']
 argv+=['probe',str((ROOT/'experiments/agent-a0/fixtures/report-v1.json').resolve()),str(out/'evidence')]
 helper_path=ROOT/'scripts/verification/check-core.py';spec=importlib.util.spec_from_file_location('probe_owner',helper_path);helper=importlib.util.module_from_spec(spec);spec.loader.exec_module(helper);owner=helper.OuterOwner();proc=None;failure=None;began=time.monotonic();deadline=began+60
 identities=[]
 classes=[] if not a.classes else sorted((a.classes.resolve()/'agent/a0').glob('*.class'))
 for path in [pathlib.Path(__file__),helper_path,ROOT/'experiments/agent-a0/fixtures/report-v1.json',image/'runtime/lib/modules',image/('app/'+image.name+'.cfg')]+classes:
  if path.is_symlink():raise ValueError('probe input symlink')
  identities.append(dict(path=str(path),sha256=hashlib.sha256(path.read_bytes()).hexdigest()))
 (out/'command.json').write_text(json.dumps(dict(argv=argv,cwd=str(out),environment=env,javaSha256=hashlib.sha256(java.read_bytes()).hexdigest(),inputIdentities=identities),indent=2)+'\n',encoding='utf-8')
 try:
  with (out/'stdout.bin').open('xb') as stdout,(out/'stderr.bin').open('xb') as stderr:
   proc=subprocess.Popen(argv,cwd=out,env=env,stdout=stdout,stderr=stderr);owner.assign(proc)
   while proc.poll() is None and time.monotonic()<deadline-6:
    if any((out/n).stat().st_size>1048576 for n in ('stdout.bin','stderr.bin')):failure='OUTPUT_CAP';break
    time.sleep(.01)
   if proc.poll() is None:failure=failure or 'DEADLINE';owner.terminate()
   code=proc.wait(timeout=max(.1,deadline-time.monotonic()))
 except BaseException as error:failure=failure or repr(error);code=proc.poll() if proc else None
 finally:
  while owner.members() and time.monotonic()<deadline-1:time.sleep(.01)
  settlement=owner.close(deadline=deadline)
  for item in identities:
   if hashlib.sha256(pathlib.Path(item['path']).read_bytes()).hexdigest()!=item['sha256']:failure=failure or 'PROBE_INPUT_CHANGED'
  if any((out/n).stat().st_size>1048576 for n in ('stdout.bin','stderr.bin')):failure=failure or 'OUTPUT_CAP'
  result=dict(actualExit=code,failure=failure,settlement=settlement,elapsedSeconds=time.monotonic()-began,capture='direct owned stdout/stderr files, complete only after empty Job')
  (out/'result.json').write_text(json.dumps(result,indent=2)+'\n',encoding='utf-8')
 return 0 if code==0 and failure is None and not settlement['beforeTermination'] and settlement['actualJobQueryObservedEmpty'] else 1
if __name__=='__main__':raise SystemExit(main())
