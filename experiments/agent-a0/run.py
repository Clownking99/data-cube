"""Explicit isolated experiment runner; no production build and no user config lookup."""
import argparse, hashlib, importlib.util, json, os, pathlib, subprocess, threading, time, uuid

ROOT = pathlib.Path(__file__).resolve().parents[2]
SOURCE = ROOT / 'experiments/agent-a0'
JDK = pathlib.Path('D:/jvms_v2.1.6_amd64/store/jdk-25.0.1+8')
GRADLE = pathlib.Path('C:/Users/hetia/.gradle/wrapper/dists/gradle-9.2.0-bin/11i5gvueggl8a5cioxuftxrik/gradle-9.2.0')

def save(path, value):
    path.write_text(json.dumps(value, indent=2, ensure_ascii=False)+'\n', encoding='utf-8')

def main():
    parser=argparse.ArgumentParser();parser.add_argument('tasks',nargs='+');parser.add_argument('--campaign',required=True);parser.add_argument('--production',action='store_true')
    args=parser.parse_args();campaign=pathlib.Path(args.campaign).resolve()
    if campaign.parent != ROOT/'build' or not campaign.name.startswith('agent-a0-'): raise ValueError('campaign must be root build/agent-a0-UUID')
    campaign.mkdir(parents=True,exist_ok=True);stage=campaign/uuid.uuid4().hex;stage.mkdir();project=stage/'project';project.mkdir()
    for name in ['home','temp','cache']: (campaign/name).mkdir(exist_ok=True)
    names=['.gitignore','settings.gradle','build.gradle','modular-sdk.gradle','README.md','run.py','gradle.lockfile','fixtures/report-v1.json']
    names += ['src/main/java/agent/a0/'+n+'.java' for n in ('Json','ReportFixture','ToolGate','McpFixture','ModelLoop','Experiment')]
    names += ['src/test/java/agent/a0/ExperimentTest.java','src/main/java/module-info.java']
    files=[SOURCE/n for n in names if (SOURCE/n).is_file()]
    if any(p.is_symlink() for p in files):raise ValueError('source symlink')
    if args.production:
        prefixes=['src','test','buildSrc','resources','drivers','gradle','datacube-brand-assets/assets','build.gradle','settings.gradle','gradlew','gradlew.bat']
        raw=subprocess.check_output(['git','ls-files','-z','--',*prefixes,':(exclude).testagent',':(exclude).testagent/**',':(exclude)**/.testagent/**',':(exclude).g10-verify-blobs.ps1'])
        files=[ROOT/p.decode() for p in raw.split(b'\0') if p]
        if any(any(part.casefold() in ('.testagent','.g10-verify-blobs.ps1') for part in p.parts) or p.is_symlink() for p in files):raise ValueError('forbidden production input')
    inputs=[]
    for p in files:
        dest=project/p.relative_to(ROOT if args.production else SOURCE);dest.parent.mkdir(parents=True,exist_ok=True);raw=p.read_bytes();dest.write_bytes(raw)
        inputs.append(dict(path=p.relative_to(ROOT).as_posix(),length=len(raw),sha256=hashlib.sha256(raw).hexdigest()))
    save(stage/'inputs.json',inputs)
    if args.production:
        build=project/'build.gradle';original=build.read_bytes();build.write_bytes(original+b"\ndependencies { implementation 'io.modelcontextprotocol.sdk:mcp:2.0.1' }\nif (providers.gradleProperty('a0NormalizeSdk').isPresent()) apply from: 'modular-sdk.gradle'\n")
        (project/'modular-sdk.gradle').write_bytes((SOURCE/'modular-sdk.gradle').read_bytes())
        overlay=[dict(path=str(p),length=p.stat().st_size,sha256=hashlib.sha256(p.read_bytes()).hexdigest()) for p in (SOURCE/'run.py',SOURCE/'modular-sdk.gradle')]
        save(stage/'overlay-inputs.json',overlay)
        save(stage/'candidate-overlay.json',dict(productionInputUnchanged=True,onlyCandidateBuildChanged='build.gradle',beforeSha256=hashlib.sha256(original).hexdigest(),afterSha256=hashlib.sha256(build.read_bytes()).hexdigest(),externalProbe='not run unless image is built successfully'))
    env={k:os.environ[k] for k in ('SystemRoot','WINDIR','PATH','COMSPEC','PATHEXT') if k in os.environ}
    env.update(JAVA_HOME=str(JDK),GRADLE_USER_HOME=str(campaign/'cache'),HOME=str(campaign/'home'),USERPROFILE=str(campaign/'home'),TEMP=str(campaign/'temp'),TMP=str(campaign/'temp'))
    env['JAVA_TOOL_OPTIONS']=f'-Duser.home={campaign/"home"} -Djava.io.tmpdir={campaign/"temp"}'
    argv=[str(JDK/'bin/java.exe'),'-Dorg.gradle.appname=gradle','-classpath',str(GRADLE/'lib/gradle-gradle-cli-main-9.2.0.jar'),'org.gradle.launcher.GradleMain','--no-daemon','--console=plain','-Dorg.gradle.java.home='+str(JDK),'-Pa0Output='+str(stage/'evidence'),*args.tasks]
    # Only the executable distribution is reused; GRADLE_USER_HOME is empty campaign-owned cache.
    helper_path=ROOT/'scripts/verification/check-core.py';spec=importlib.util.spec_from_file_location('a0_owner',helper_path);helper=importlib.util.module_from_spec(spec);spec.loader.exec_module(helper)
    owner=helper.OuterOwner();p=None;exit_code=None;overflow=[];streams=[];threads=[];failure=None;forced=False;assigned=False;started=time.monotonic();deadline=started+600
    save(stage/'command.json',dict(argv=argv,cwd=str(project),environment=env,timeoutSeconds=600,ownerToolSha256=hashlib.sha256(helper_path.read_bytes()).hexdigest()))
    def drain(stream, path, state):
        count=0
        try:
            with path.open('xb') as out:
                while True:
                    data=stream.read(16384)
                    if not data:state['eof']=True;break
                    if count+len(data)>16*1024*1024:overflow.append(path.name);state['overflow']=True;break
                    written=out.write(data)
                    if written!=len(data):raise IOError('short write')
                    count+=written
        except BaseException as error:state['error']=repr(error)
        finally:state['bytes']=count
    try:
        p=subprocess.Popen(argv,cwd=project,env=env,stdout=subprocess.PIPE,stderr=subprocess.PIPE);owner.assign(p);assigned=True
        for stream,name in [(p.stdout,'stdout.bin'),(p.stderr,'stderr.bin')]:
            state=dict(name=name,eof=False,error=None,overflow=False);streams.append(state)
            t=threading.Thread(target=drain,args=(stream,stage/name,state),daemon=True);threads.append(t);t.start()
        while p.poll() is None and time.monotonic()<deadline-10 and not overflow and not any(s['error'] for s in streams):time.sleep(.05)
        if p.poll() is None:forced=True;failure='DEADLINE_OR_STREAM_FAILURE';owner.terminate()
        exit_code=p.wait(timeout=max(.1,deadline-time.monotonic()))
    except BaseException as error:
        failure=failure or repr(error)
    finally:
        natural_settlement=[];settle_until=min(deadline-1,time.monotonic()+5)
        while True:
            members=owner.members();natural_settlement.append(dict(tick=time.monotonic_ns(),members=members))
            if not members or time.monotonic()>=settle_until:break
            time.sleep(.01)
        settlement=owner.close(deadline=deadline);settlement['naturalQueries']=natural_settlement
        forced=forced or bool(settlement['beforeTermination'])
        if p is not None:
            try:exit_code=p.wait(timeout=max(.1,deadline-time.monotonic()))
            except subprocess.TimeoutExpired:failure=failure or 'PHYSICAL_EXIT_NOT_OBSERVED'
        for t in threads:t.join(timeout=max(0,deadline-time.monotonic()))
        save(stage/'result.json',dict(actualExitCode=exit_code,elapsedSeconds=time.monotonic()-started,settlement=settlement,assigned=assigned,failure=failure,forcedCleanup=forced,overflow=overflow,streams=streams,streamsJoined=all(not t.is_alive() for t in threads)))
        for item in inputs:
            raw=(ROOT/item['path']).read_bytes()
            if hashlib.sha256(raw).hexdigest()!=item['sha256']:raise RuntimeError('experiment source changed while running')
        if args.production:
            for item in overlay:
                if hashlib.sha256(pathlib.Path(item['path']).read_bytes()).hexdigest()!=item['sha256']:raise RuntimeError('overlay source changed while running')
    print(stage,flush=True)
    return 0 if exit_code==0 and assigned and failure is None and not forced and not overflow and all(not t.is_alive() for t in threads) and all(s['eof'] and not s['error'] and not s['overflow'] for s in streams) and settlement['actualJobQueryObservedEmpty'] else 1

if __name__=='__main__':raise SystemExit(main())
